package com.trading.app.service

import com.trading.app.dto.BillDraftDTO
import com.trading.app.dto.BillDraftDTO.LineDraft
import com.trading.app.entity.Product
import com.trading.app.entity.ledger.Transaction
import com.trading.app.exception.ValidationException
import com.trading.app.repository.PartyRepository
import com.trading.app.repository.ProductRepository
import com.trading.app.repository.TransactionRepository
import com.trading.app.util.BillNameMatcher
import com.trading.app.util.FinancialYears
import groovy.transform.PackageScope
import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.PDDocument
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.multipart.MultipartFile

/**
 * Bill import — text-layer extraction from digital PDFs + regex parsing + master matching.
 * Parsing lives in BillTextParser (pure, testable); this class does I/O + repo lookups.
 */
@Service
class BillImportService {

    private static final Logger log = LoggerFactory.getLogger(BillImportService.class)

    @PackageScope final FirmSettingsService firmSettingsService
    @PackageScope final PartyRepository partyRepository
    @PackageScope final ProductRepository productRepository
    @PackageScope final TransactionRepository transactionRepository

    BillImportService(FirmSettingsService firmSettingsService,
                      PartyRepository partyRepository,
                      ProductRepository productRepository,
                      TransactionRepository transactionRepository) {
        this.firmSettingsService = firmSettingsService
        this.partyRepository = partyRepository
        this.productRepository = productRepository
        this.transactionRepository = transactionRepository
    }

    @Transactional(readOnly = true)
    BillDraftDTO parseBill(MultipartFile file) {
        validateFile(file)
        def firmSettings = firmSettingsService.getSettings()
        if (!firmSettings?.gstNumber?.trim()) {
            throw new ValidationException("Firm GSTIN not set. Configure it in Settings before importing bills.")
        }
        // Read bytes ONCE — reused for both text extraction and later persistence as PRIMARY_BILL.
        byte[] pdfBytes = file.bytes
        List<List<BillRows.Row>> pages = readPages(pdfBytes)
        if (!pages.any()) {
            throw new ValidationException("Could not extract text from PDF. Is it a scanned image? Only digital PDFs are supported.")
        }

        BillDraftDTO draft
        try {
            draft = BillTextParser.parse(pages, firmSettings.gstNumber.trim())
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw new ValidationException(e.message)
        }

        validateFirmName(draft, firmSettings, draft.rawText.split(/\n/) as List<String>)
        matchParty(draft)
        matchProducts(draft)
        checkDuplicateTransaction(draft)
        addWarnings(draft)

        // Keep the raw PDF so commit can persist it as the primary bill.
        draft.rawPdfBytes = pdfBytes
        draft.rawPdfFilename = file.originalFilename ?: "bill.pdf"
        draft.rawPdfContentType = file.contentType ?: "application/pdf"
        return draft
    }

    /** Detect at scan time: same invoice number for the matched party → duplicate. Also warn for unmapped parties. */
    private void checkDuplicateTransaction(BillDraftDTO draft) {
        if (!draft.invoiceNumber?.trim()) return
        
        // A number comes back every financial year, and a sale may have the number of a purchase.
        def sameYear = { Transaction t -> !draft.invoiceDate || FinancialYears.startOf(t.transactionDate.toLocalDate()) == FinancialYears.startOf(draft.invoiceDate) }
        if (draft.partyId) {
            def dupe = transactionRepository.findByCancelledAtIsNullAndInvoiceNumberIgnoreCaseAndPartyId(draft.invoiceNumber.trim(), draft.partyId).find { it.type == draft.direction && sameYear(it) }
            if (dupe) {
                draft.duplicateOfTransactionId = dupe.id
                return
            }
        }
        
        // Also warn if same invoice exists for ANY party (could be duplicate with wrong party match)
        def allWithInvoice = transactionRepository.findByCancelledAtIsNullAndInvoiceNumberIgnoreCase(draft.invoiceNumber.trim()).findAll { it.party?.id != draft.partyId && sameYear(it) }
        if (!allWithInvoice.isEmpty()) {
            def partyName = allWithInvoice[0].party?.name ?: "unknown"
            draft.warnings << "Invoice number '${draft.invoiceNumber}' already exists (for party: ${partyName}). Verify this is not a duplicate."
        }
    }

    // ── PDF I/O ──────────────────────────────────────────────────────────────

    private void validateFile(MultipartFile file) {
        if (!file || file.empty) throw new ValidationException("No file uploaded")
        if (file.size > 5 * 1024 * 1024) throw new ValidationException("File exceeds 5MB limit")
        def ct = file.contentType ?: ""
        def name = file.originalFilename ?: ""
        if (!ct.equalsIgnoreCase("application/pdf") && !name.toLowerCase().endsWith(".pdf")) {
            throw new ValidationException("Only PDF files are supported")
        }
    }

    private List<List<BillRows.Row>> readPages(byte[] pdfBytes) {
        PDDocument doc = null
        try {
            doc = Loader.loadPDF(pdfBytes)
            if (doc.numberOfPages > 10) throw new ValidationException("PDF exceeds 10 pages limit")
            return BillRows.pages(doc)
        } catch (ValidationException e) {
            throw e
        } catch (Exception e) {
            log.warn("PDF text extraction failed", e)
            throw new ValidationException("Could not read PDF: ${e.message}")
        } finally {
            doc?.close()
        }
    }

    // ── Firm validation ──────────────────────────────────────────────────────
    // Algorithm: Find OUR GSTIN on bill → extract firm name from that section → fuzzy match
    // Why: Works for any bill format (SALE, PURCHASE, any layout)

    private void validateFirmName(BillDraftDTO draft, def firmSettings, List<String> lines) {
        if (!firmSettings.firmName?.trim() || !firmSettings.gstNumber?.trim()) {
            draft.firmNameValidation = "NOT_FOUND"
            draft.firmNameValidationReason = "Firm name or GST not configured in Settings"
            return
        }

        String ourGstin = firmSettings.gstNumber.trim().toUpperCase()
        String ourGstinLine = lines.find { it.toUpperCase().contains(ourGstin) }

        if (!ourGstinLine) {
            draft.firmNameValidation = "NOT_FOUND"
            draft.firmNameValidationReason = "Your firm's GST (${ourGstin}) not found on this bill — this bill may not belong to your firm"
            draft.warnings << draft.firmNameValidationReason
            return
        }

        // Delegate to the same shape-filter BillTextParser uses for party name — one source
        // of truth for "is this line a firm name?" and same walk-back depth.
        String firmNameOnBill = BillTextParser.findFirmNameAboveGstin(lines, ourGstin)

        if (!firmNameOnBill?.trim()) {
            draft.firmNameValidation = "NOT_FOUND"
            draft.firmNameValidationReason = "Firm name not found near your GST — you can edit it manually"
            return  // No warning added — user can type it in
        }

        // Fuzzy match: extracted name vs configured firm name
        if (BillTextParser.fuzzyNameMatch(firmNameOnBill, firmSettings.firmName)) {
            draft.firmNameValidation = "MATCH"
            draft.firmNameValidationReason = "Firm verified ✓"
        } else {
            // Mismatch but allow save (non-blocking warning, shown in card only, not in warnings list)
            draft.firmNameValidation = "MISMATCH"
            draft.firmNameValidationReason = "Bill: '${firmNameOnBill}' | Your firm: '${firmSettings.firmName}' — is this OK?"
            // Don't add to draft.warnings — avoid duplicate display
        }
    }


    // ── Master matching ──────────────────────────────────────────────────────

    private void matchParty(BillDraftDTO draft) {
        // Primary: GSTIN match (B2B — deterministic).
        if (draft.partyGstin) {
            def hit = partyRepository.findByGstNumber(draft.partyGstin)
            if (hit.isPresent()) {
                draft.partyId = hit.get().id
                draft.partyName = hit.get().name
                return
            }
        }
        // Fallback: name match (case-insensitive, whitespace-normalised).
        // Needed for B2C parties (no GSTIN) — name is the unique key per owner.
        if (draft.partyName) {
            def all = partyRepository.findAll()
            def key = normaliseName(draft.partyName)
            def hit = all.find { normaliseName(it.name) == key }
            if (hit) {
                draft.partyId = hit.id
                draft.partyName = hit.name  // authoritative casing from DB
            }
        }
    }

    private static String normaliseName(String s) {
        return s ? s.trim().replaceAll(/\s+/, " ").toLowerCase() : ""
    }

    private void matchProducts(BillDraftDTO draft) {
        if (!draft.lines) return
        List<Product> all = productRepository.findAll()
        draft.lines.each { LineDraft line ->
            // Names differ from bill to bill, and several products can have one HSN code: the name decides, the code only adds to it.
            List<Map> ranked = all.collect { p -> def hsn = BillNameMatcher.sameHsn(line.hsn, p.hsnCode), name = BillNameMatcher.productLikeness(line.rawName, p.name); [product: p, name: name, hsn: hsn, all: name + (hsn ? 0.15G : 0.0G)] }
                .findAll { it.all >= 0.15G }.toSorted { a, b -> b.all <=> a.all ?: a.product.id <=> b.product.id }
            line.suggestedIds = ranked.take(5)*.product*.id
            // Chosen without asking only when a single one can be meant; the others are the first ones in the list.
            List<Map> possible = ranked.findAll { BillNameMatcher.sameProduct(line.rawName, (it.product as Product).name, it.hsn as Boolean) }, equal = possible.findAll { it.name == 1.0G }
            Product hit = (equal ?: possible).with { it.size() == 1 ? it[0].product as Product : null }
            if (hit) {
                line.productId = hit.id
                line.matchedProductName = hit.name
                // line.gstRate stays as printed, so that the review page can show a difference
                if (!hit.gstRate) {
                    draft.warnings << "Product '${hit.name}' has no GST rate configured. Set the rate before finalizing."
                }
            }
        }
    }

    // ── Warnings for the review UI ──────────────────────────────────────────

    private void addWarnings(BillDraftDTO draft) {
        if (!draft.invoiceNumber) draft.warnings << "Invoice number not detected — enter manually."
        if (!draft.invoiceDate) draft.warnings << "Invoice date not detected — enter manually."
        if (!draft.partyName) draft.warnings << "Party name not detected — enter manually."
        if (draft.billTotal == null || draft.billTotal <= 0) draft.warnings << "Bill total not detected — verify manually."
        def unmatched = draft.lines.count { !it.productId }
        if (unmatched > 0) {
            draft.warnings << "${unmatched} line item(s) not matched to product master. Pick the product from the list, or add it as new."
        }
        if (!draft.billTotal || draft.lines.any { it.taxable == null }) return
        // What the ticked lines will come to, against what the bill says.
        BigDecimal goods = draft.lines.sum { it.taxable } as BigDecimal
        BigDecimal all = draft.lines.sum { it.taxable + GstCalculator.calculateGstAmount(it.taxable, it.gstRate) } as BigDecimal
        if (draft.lines && (goods - draft.billTotal).abs() <= 1.0G && (all - draft.billTotal).abs() > 1.0G) {
            draft.warnings << "The rates on this bill seem to have GST in them already. This app adds GST on top, so enter the rates without GST."
        } else if (draft.lines && (all - draft.billTotal).abs() > 2.0G) {
            draft.warnings << ("The lines come to ₹${all} with GST, the bill says ₹${draft.billTotal}. A line may be missing, or the bill has freight, a discount or an old balance of its own." as String)
        }
    }
}
