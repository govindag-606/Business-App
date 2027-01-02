package com.trading.app.service

import com.trading.app.dto.BillDraftDTO
import com.trading.app.dto.BillDraftDTO.LineDraft
import com.trading.app.dto.BillImportForm
import com.trading.app.entity.Product
import com.trading.app.entity.ledger.Transaction
import com.trading.app.entity.ledger.TransactionType
import com.trading.app.entity.party.Party
import com.trading.app.entity.party.PartyType
import com.trading.app.exception.ValidationException
import com.trading.app.repository.PartyRepository
import com.trading.app.repository.TransactionRepository
import com.trading.app.util.InputValidator
import groovy.transform.PackageScope
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

import java.time.LocalDate
import java.time.LocalDateTime

/** Saves a reviewed bill: new party, every line, payment and PDF together, or nothing at all. */
@Service
class BillCommitService {

    private static final Logger log = LoggerFactory.getLogger(BillCommitService.class)

    @PackageScope final TransactionService transactionService
    @PackageScope final PartyService partyService
    @PackageScope final ProductService productService
    @PackageScope final AccountService accountService
    @PackageScope final DocumentService documentService
    @PackageScope final TransactionRepository transactionRepository
    @PackageScope final PartyRepository partyRepository
    @PackageScope final InputValidator inputValidator

    BillCommitService(TransactionService transactionService, PartyService partyService, ProductService productService, AccountService accountService,
                      DocumentService documentService, TransactionRepository transactionRepository, PartyRepository partyRepository, InputValidator inputValidator) {
        this.transactionService = transactionService
        this.partyService = partyService
        this.productService = productService
        this.accountService = accountService
        this.documentService = documentService
        this.transactionRepository = transactionRepository
        this.partyRepository = partyRepository
        this.inputValidator = inputValidator
    }

    /** Returns what to tell the user. */
    @Transactional
    String commit(BillDraftDTO draft, BillImportForm form) {
        if (!form.verified) throw new ValidationException("Tick 'I have reviewed and confirm these details' before saving.")
        if (form.direction == null) throw new ValidationException("Choose sale or purchase.")
        BigDecimal paid = form.paidAmount ?: 0.0G
        if (paid < 0.0G) throw new ValidationException("Initial payment cannot be negative")
        List<Integer> taken = linesToSave(draft, form)
        Map<Integer, Product> products = taken.collectEntries { i -> [i, naming(draft, i) { productService.getById(form.lines[i].productId) }] }

        LocalDateTime date = form.invoiceDate?.trim()
            ? LocalDate.parse(form.invoiceDate.trim()).atStartOfDay()
            : (draft.invoiceDate ? draft.invoiceDate.atStartOfDay() : LocalDateTime.now())
        Party party = partyFor(draft, form, date.toLocalDate())
        if (!(party.type in [PartyType.BOTH, usualType(form)]))
            throw new ValidationException("'${party.name}' is saved as ${party.type}, so a ${form.direction} bill cannot be saved for it. A party you both buy from and sell to needs the type BOTH.")
        List<String> warnings = warningsFor(party, form)

        int first = taken[0]      // carries the payment and the PDF
        Transaction main = null
        // Always the lower product first, as on the edit page, so that two saves with the same two products do not block each other.
        taken.toSorted { products[it].id }.each { i ->
            BillImportForm.Line line = form.lines[i]
            BigDecimal paidHere = i == first ? paid : 0.0G
            def txn = new Transaction(
                party: party,
                product: products[i],
                quantity: line.quantity,
                rate: line.rate,
                discountAmount: 0.0G,
                transactionDate: date,
                type: form.direction,
                invoiceNumber: form.invoiceNumber?.trim(),
                initialPayment: paidHere,
                keepPaise: true,
                remarks: line.description?.trim()?.take(500) ?: null
            )
            txn.applyProductGst()
            txn.calculateAmount()
            naming(draft, i) {
                if (paidHere > txn.amount) throw new ValidationException("Initial payment (₹${paidHere}) cannot exceed transaction amount (₹${txn.amount}).")
                Long account = paidHere > 0.0G ? (form.initialAccountId ?: accountService.getDefaultCashAccount().id) : null
                def saved = transactionService.createTransaction(txn, 0.0G, account)
                if (i == first) main = saved
            }
        }
        storePdf(draft, main)

        taken.each { i ->
            BigDecimal onBill = form.lines[i].gstRate, ours = products[i].gstRate
            if (onBill != null && ours != null && (onBill - ours).abs() > 0.01G)
                warnings << ("Bill's GST rate (${onBill}%) differs from product '${products[i].name}' master (${ours}%) — transaction saved with product's rate." as String)
        }
        List<Integer> left = draft.lines.indices.findAll { !(it in taken) }
        if (left) warnings << ("Left out, because not ticked: ${left.collect { nameOf(draft, it) }.join(', ')}" as String)
        String message = "Transaction #${main.id} created from bill" + (taken.size() > 1 ? " + ${taken.size() - 1} line(s)" : "")
        return warnings ? "${message} — ${warnings.join(' | ')}" : message
    }

    private List<Integer> linesToSave(BillDraftDTO draft, BillImportForm form) {
        if (form.lines.size() > Math.max(draft.lines.size(), 1)) throw new ValidationException("This page does not fit the bill. Upload the bill again.")
        List<Integer> taken = form.lines.findIndexValues { it.take }*.intValue()
        if (!taken) throw new ValidationException("Tick at least one line to save.")
        taken.each { i -> naming(draft, i) { checkLine(form.lines[i], draft.lines[i]) } }
        return taken
    }

    private void checkLine(BillImportForm.Line line, LineDraft read) {
        if (line.productId == null) throw new ValidationException("Product must be selected")
        inputValidator.validateQuantity(line.quantity)
        inputValidator.validateRate(line.rate)
        if (read != null && !read.fits(line.quantity, line.rate) && !line.right) {
            BigDecimal worth = (line.quantity * line.rate).setScale(2, java.math.RoundingMode.HALF_UP)
            throw new ValidationException("${line.quantity} × ₹${line.rate} is ₹${worth}, but the bill says ₹${read.taxable}. Correct the quantity or rate, or tick 'These figures are right'.")
        }
    }

    private static String nameOf(BillDraftDTO draft, int i) { "Line ${i + 1} (${draft.lines[i].rawName ?: 'no name'})" }

    /** Puts the name of the line in front of a refusal. */
    private static <T> T naming(BillDraftDTO draft, int i, Closure<T> work) {
        try {
            return work.call()
        } catch (ValidationException e) {
            throw draft.lines[i] ? new ValidationException("${nameOf(draft, i)}: ${e.message}", e) : e
        }
    }

    private static PartyType usualType(BillImportForm form) { form.direction == TransactionType.PURCHASE ? PartyType.SUPPLIER : PartyType.BUYER }

    private Party partyFor(BillDraftDTO draft, BillImportForm form, LocalDate day) {
        if (draft.partyId) return partyService.getEntityById(draft.partyId)
        if (!form.confirmNewParty) throw new ValidationException("New party detected — tick the confirm box to create it.")
        if (!form.partyName?.trim()) throw new ValidationException("Party name required")
        BigDecimal opening = form.openingBalance
        if (opening == null || opening < 0.0G) throw new ValidationException("Opening balance cannot be negative")
        // An earlier import may have created this party already.
        def cleanName = form.partyName.trim().replaceAll(/\s+/, " ")
        def existing = partyRepository.findAll().find { it.name?.trim()?.replaceAll(/\s+/, " ")?.equalsIgnoreCase(cleanName) }
        if (existing && opening > 0.0G) throw new ValidationException("'${existing.name}' is already saved, so an amount from before this bill cannot be set here. Leave it at 0.")
        if (existing) return existing
        def created = partyService.createParty(new Party(
            name: cleanName,
            gstNumber: form.partyGstin?.trim(),
            type: usualType(form),
            openingBalance: form.direction == TransactionType.PURCHASE ? opening : -opening,      // plus = we owe them
            openingBalanceDate: day
        ))
        return partyService.getEntityById(created.id)
    }

    /** Worth a look, but no reason to refuse. */
    private List<String> warningsFor(Party party, BillImportForm form) {
        List<String> warnings = []
        def number = form.invoiceNumber?.trim()
        def same = number ? transactionRepository.findByCancelledAtIsNullAndInvoiceNumberAndPartyId(number, party.id) : []
        if (same) warnings << ("Invoice number '${number}' already exists for this party (transaction #${same[0].id})." as String)
        return warnings
    }

    private void storePdf(BillDraftDTO draft, Transaction bill) {
        if (!draft.rawPdfBytes) return
        try {
            documentService.uploadBillBytes(draft.rawPdfBytes, draft.rawPdfFilename, draft.rawPdfContentType, bill.id, "Imported bill (invoice ${bill.invoiceNumber ?: '-'})")
        } catch (ValidationException e) {
            log.warn("Bill PDF could not be stored, import undone: {}", e.message)
            throw new ValidationException("The PDF of the bill could not be stored, so nothing was saved. Please try again.", e)
        }
    }
}
