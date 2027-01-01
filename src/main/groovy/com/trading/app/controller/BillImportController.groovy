package com.trading.app.controller

import com.trading.app.dto.BillDraftDTO
import com.trading.app.entity.ledger.Transaction
import com.trading.app.entity.ledger.TransactionType
import com.trading.app.entity.party.Party
import com.trading.app.entity.party.PartyType
import com.trading.app.exception.ValidationException
import com.trading.app.repository.PartyRepository
import com.trading.app.repository.TransactionRepository
import com.trading.app.service.AccountService
import com.trading.app.service.BillImportService
import com.trading.app.service.DocumentService
import com.trading.app.service.PartyService
import com.trading.app.service.ProductService
import com.trading.app.service.TransactionService
import jakarta.servlet.http.HttpSession
import java.time.LocalDate
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.multipart.MultipartFile
import org.springframework.web.servlet.mvc.support.RedirectAttributes

import java.time.LocalDateTime

/**
 * Bill import: upload PDF, review extracted data, commit as transaction.
 * Draft is session-cached — no DB persistence between steps.
 */
@Controller
@RequestMapping("/transactions/import-bill")
@org.springframework.security.access.prepost.PreAuthorize("hasAuthority('CAP_IMPORT_BILL')")
class BillImportController {

    private static final Logger log = LoggerFactory.getLogger(BillImportController.class)
    private static final String DRAFT_ATTR_PREFIX = "billDraft_"

    private final BillImportService billImportService
    private final TransactionService transactionService
    private final PartyService partyService
    private final ProductService productService
    private final AccountService accountService
    private final TransactionRepository transactionRepository
    private final PartyRepository partyRepository
    private final DocumentService documentService

    BillImportController(BillImportService billImportService,
                         TransactionService transactionService,
                         PartyService partyService,
                         ProductService productService,
                         AccountService accountService,
                         TransactionRepository transactionRepository,
                         PartyRepository partyRepository,
                         DocumentService documentService) {
        this.billImportService = billImportService
        this.transactionService = transactionService
        this.partyService = partyService
        this.productService = productService
        this.accountService = accountService
        this.transactionRepository = transactionRepository
        this.partyRepository = partyRepository
        this.documentService = documentService
    }

    @GetMapping
    String uploadForm() {
        return "bill-import-upload"
    }

    @PostMapping
    String uploadBill(@RequestParam("file") MultipartFile file,
                      HttpSession session,
                      RedirectAttributes redirectAttributes) {
        try {
            def draft = billImportService.parseBill(file)
            session.setAttribute(DRAFT_ATTR_PREFIX + draft.draftId, draft)
            return "redirect:/transactions/import-bill/${draft.draftId}/review"
        } catch (ValidationException e) {
            redirectAttributes.addFlashAttribute("error", e.message)
            return "redirect:/transactions/import-bill"
        } catch (Exception e) {
            log.error("Bill import failed", e)
            redirectAttributes.addFlashAttribute("error", "Bill import failed. Please check the file is a readable PDF or image and try again.")
            return "redirect:/transactions/import-bill"
        }
    }

    @GetMapping("/{draftId}/review")
    String reviewDraft(@org.springframework.web.bind.annotation.PathVariable String draftId,
                       HttpSession session,
                       Model model,
                       RedirectAttributes redirectAttributes) {
        def draft = session.getAttribute(DRAFT_ATTR_PREFIX + draftId) as BillDraftDTO
        if (!draft) {
            redirectAttributes.addFlashAttribute("error", "Draft expired. Please re-upload.")
            return "redirect:/transactions/import-bill"
        }
        model.addAttribute("draft", draft)
        model.addAttribute("allProducts", productService.getAllProducts())
        model.addAttribute("accounts", accountService.getAssetAccounts())
        return "bill-import-review"
    }

    @PostMapping("/{draftId}/commit")
    String commitDraft(@org.springframework.web.bind.annotation.PathVariable String draftId,
                       @RequestParam(name = "direction") String direction,
                       @RequestParam(name = "verified", required = false, defaultValue = "false") Boolean verified,
                       @RequestParam(name = "confirmNewParty", required = false, defaultValue = "false") Boolean confirmNewParty,
                       @RequestParam(name = "partyName", required = false) String partyName,
                       @RequestParam(name = "partyGstin", required = false) String partyGstin,
                       @RequestParam(name = "openingBalance", required = false, defaultValue = "0") BigDecimal openingBalance,
                       @RequestParam(name = "invoiceNumber", required = false) String invoiceNumber,
                       @RequestParam(name = "invoiceDate", required = false) String invoiceDateStr,
                       @RequestParam("productId") Long productId,
                       @RequestParam("quantity") BigDecimal quantity,
                       @RequestParam("rate") BigDecimal rate,
                       @RequestParam(name = "extractedGst", required = false) BigDecimal extractedGst,
                       @RequestParam(name = "lineDescription", required = false) String lineDescription,
                       @RequestParam(name = "paidAmount", required = false, defaultValue = "0") BigDecimal paidAmount,
                       @RequestParam(name = "initialAccountId", required = false) Long initialAccountId,
                       HttpSession session,
                       RedirectAttributes redirectAttributes) {
        def draft = session.getAttribute(DRAFT_ATTR_PREFIX + draftId) as BillDraftDTO
        if (!draft) {
            redirectAttributes.addFlashAttribute("error", "Draft expired. Please re-upload.")
            return "redirect:/transactions/import-bill"
        }
        // Warnings (non-blocking)
        String typeWarning = null
        String dupeWarning = null
        String gstWarning = null

        try {
            // ── Hard gate: user must confirm they've verified ──
            if (!verified) {
                throw new ValidationException("Tick 'I have reviewed and confirm these details' before saving.")
            }

            def txnType = TransactionType.valueOf(direction)

            // ── Field sanity (belt-and-braces; UI enforces but never trust browser) ──
            if (productId == null) throw new ValidationException("Product must be selected")
            if (quantity == null || quantity <= 0.0G) throw new ValidationException("Quantity must be greater than zero")
            if (rate == null || rate <= 0.0G) throw new ValidationException("Rate must be greater than zero")
            if (paidAmount == null) paidAmount = 0.0G
            if (paidAmount < 0.0G) throw new ValidationException("Initial payment cannot be negative")

            // ── Resolve party ──
            Long partyId = draft.partyId
            if (!partyId) {
                if (!confirmNewParty) {
                    throw new ValidationException("New party detected — tick the confirm box to create it.")
                }
                if (!partyName?.trim()) throw new ValidationException("Party name required")
                if (openingBalance == null || openingBalance < 0.0G) {
                    throw new ValidationException("Opening balance cannot be negative")
                }
                // Defensive: check name uniqueness BEFORE trying to insert. If a party with this
                // name already exists (e.g. earlier bill import created it), reuse it silently.
                def cleanName = partyName.trim().replaceAll(/\s+/, " ")
                def existing = partyRepository.findAll().find {
                    it.name?.trim()?.replaceAll(/\s+/, " ")?.equalsIgnoreCase(cleanName)
                }
                if (existing) {
                    partyId = existing.id
                } else {
                    def newParty = new Party(
                        name: cleanName,
                        gstNumber: partyGstin?.trim(),
                        type: (txnType == TransactionType.PURCHASE ? PartyType.SUPPLIER : PartyType.BUYER),
                        openingBalance: openingBalance ?: 0.0G
                    )
                    def savedDto = partyService.createParty(newParty)
                    partyId = savedDto.id
                }
            }

            // ── Party-type sanity (warn only; don't block) ──
            def partyEntity = partyService.getEntityById(partyId)
            if (partyEntity.type == PartyType.BUYER && txnType == TransactionType.PURCHASE) {
                typeWarning = "Party '${partyEntity.name}' is a BUYER but this is a PURCHASE — verify this is correct."
            } else if (partyEntity.type == PartyType.SUPPLIER && txnType == TransactionType.SALE) {
                typeWarning = "Party '${partyEntity.name}' is a SUPPLIER but this is a SALE — verify this is correct."
            }

            // ── Duplicate detection (warning only; database constraint enforces uniqueness) ──
            def cleanInvNo = invoiceNumber?.trim()
            if (cleanInvNo) {
                def dupes = transactionRepository.findByCancelledAtIsNullAndInvoiceNumberAndPartyId(cleanInvNo, partyId)
                if (!dupes.isEmpty()) {
                    dupeWarning = "Invoice number '${cleanInvNo}' already exists for this party (transaction #${dupes[0].id})."
                }
            }

            // ── Resolve date ──
            def txnDate = invoiceDateStr?.trim() \
                ? LocalDate.parse(invoiceDateStr.trim()).atStartOfDay() \
                : (draft.invoiceDate ? draft.invoiceDate.atStartOfDay() : LocalDateTime.now())

            // ── Create transaction (single line, v1) ──
            def product = productService.getById(productId)

            // ── GST-mismatch soft warning (product vs bill line) ──
            if (extractedGst != null && product.gstRate != null
                && (extractedGst - product.gstRate).abs() > 0.01G) {
                gstWarning = "Bill's GST rate (${extractedGst}%) differs from product '${product.name}' master (${product.gstRate}%) — transaction saved with product's rate."
            }

            def txn = new Transaction(
                party: partyEntity,
                product: product,
                quantity: quantity,
                rate: rate,
                discountAmount: 0.0G,
                transactionDate: txnDate,
                type: txnType,
                invoiceNumber: cleanInvNo,
                initialPayment: paidAmount,
                keepPaise: true,
                remarks: lineDescription?.trim()?.take(500) ?: null
            )
            txn.applyProductGst()
            txn.calculateAmount()
            if (paidAmount > 0.0G && paidAmount > txn.amount) {
                throw new ValidationException("Initial payment (₹${paidAmount}) cannot exceed transaction amount (₹${txn.amount}).")
            }
            Long acctId = paidAmount > 0.0G ? (initialAccountId ?: accountService.getDefaultCashAccount().id) : null
            def saved = transactionService.createTransaction(txn, 0.0G, acctId)

            // SG65 (owner-approved 2026-12-30): save every parsed line as its own transaction,
            // not just line 0. Lines 2..N reuse the UI-edited party/invoice/date/type but take
            // their own product/qty/rate/description straight from the parsed draft. A line
            // whose parser did not resolve a productId is skipped (collected into skipWarning).
            int extraCreated = 0
            List<String> unmatchedLineNames = []
            if (draft.lines?.size() > 1) {
                draft.lines.drop(1).each { BillDraftDTO.LineDraft line ->
                    if (line.productId == null) {
                        unmatchedLineNames << (line.rawName ?: 'unnamed')
                        return
                    }
                    if (line.quantity == null || line.quantity <= 0.0G) return
                    if (line.rate == null || line.rate <= 0.0G) return
                    def lineProduct = productService.getById(line.productId)
                    def lineTxn = new Transaction(
                        party: partyEntity,
                        product: lineProduct,
                        quantity: line.quantity,
                        rate: line.rate,
                        discountAmount: 0.0G,
                        transactionDate: txnDate,
                        type: txnType,
                        invoiceNumber: cleanInvNo,
                        initialPayment: 0.0G,         // Initial payment stays on line 1 only.
                        keepPaise: true,
                        remarks: line.description?.trim()?.take(500) ?: null
                    )
                    lineTxn.applyProductGst()
                    lineTxn.calculateAmount()
                    transactionService.createTransaction(lineTxn, 0.0G, null)
                    extraCreated++
                }
            }

            // Persist the uploaded PDF as the transaction's PRIMARY_BILL so View Invoice
            // serves the real bill instead of the app-generated template.
            String billWarning = null
            if (draft.rawPdfBytes != null && draft.rawPdfBytes.length > 0) {
                try {
                    documentService.uploadBillBytes(
                        draft.rawPdfBytes,
                        draft.rawPdfFilename,
                        draft.rawPdfContentType,
                        saved.id,
                        "Imported bill (invoice ${cleanInvNo ?: '-'})"
                    )
                } catch (Exception e) {
                    log.warn("Transaction {} created but bill PDF could not be stored: {}", saved.id, e.message)
                    billWarning = "The bill PDF could not be stored — you can upload it manually from the edit page."
                }
            }

            session.removeAttribute(DRAFT_ATTR_PREFIX + draftId)
            def extraSuffix = extraCreated > 0 ? " + ${extraCreated} line(s)" : ""
            def msg = "Transaction #${saved.id} created from bill${extraSuffix}"
            def warns = []
            if (typeWarning) warns << typeWarning
            if (dupeWarning) warns << dupeWarning
            if (gstWarning) warns << gstWarning
            if (billWarning) warns << billWarning
            if (unmatchedLineNames) {
                warns << "${unmatchedLineNames.size()} line(s) skipped (no matching product): ${unmatchedLineNames.take(3).join(', ')}${unmatchedLineNames.size() > 3 ? '…' : ''} — add them manually from the transaction edit page."
            }
            if (warns) msg += " — " + warns.join(" | ")
            redirectAttributes.addFlashAttribute("success", msg)
            return "redirect:/transactions"

        } catch (ValidationException e) {
            redirectAttributes.addFlashAttribute("error", e.message)
            return "redirect:/transactions/import-bill/${draftId}/review"
        } catch (Exception e) {
            log.error("Bill commit failed", e)
            redirectAttributes.addFlashAttribute("error", "Could not save the imported bill. Please try again.")
            return "redirect:/transactions/import-bill/${draftId}/review"
        }
    }
}
