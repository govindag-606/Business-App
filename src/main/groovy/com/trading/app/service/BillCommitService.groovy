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
import com.trading.app.util.FinancialYears
import com.trading.app.util.InputValidator
import com.trading.app.util.UnitOfMeasure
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
        inputValidator.validateTwoDecimals(paid, "Initial payment")
        List<Integer> taken = linesToSave(draft, form)
        Map<Integer, Product> products = taken.collectEntries { i -> [i, naming(draft, i) { productService.getById(form.lines[i].productId) }] }

        taken.each { i -> naming(draft, i) { checkUnit(form.lines[i], draft.lines[i], products[i]) } }

        LocalDateTime date = form.invoiceDate?.trim()
            ? LocalDate.parse(form.invoiceDate.trim()).atStartOfDay()
            : (draft.invoiceDate ? draft.invoiceDate.atStartOfDay() : LocalDateTime.now())
        Party party = partyFor(draft, form, date.toLocalDate())
        if (!(party.type in [PartyType.BOTH, usualType(form)]))
            throw new ValidationException("'${party.name}' is saved as ${party.type}, so a ${form.direction} bill cannot be saved for it. A party you both buy from and sell to needs the type BOTH.")
        refuseDuplicate(party, form, date.toLocalDate())
        List<String> warnings = []

        Map<Integer, Transaction> bills = taken.collectEntries { i ->
            BillImportForm.Line line = form.lines[i]
            def txn = new Transaction(
                party: party,
                product: products[i],
                quantity: line.quantity,
                rate: line.rate,
                discountAmount: line.discount ?: 0.0G,
                transactionDate: date,
                type: form.direction,
                invoiceNumber: form.invoiceNumber?.trim(),
                keepPaise: true,
                remarks: line.description?.trim()?.take(500) ?: null
            )
            txn.applyProductGst()
            txn.calculateAmount()
            [i, txn]
        }
        int linesPaid = spread(paid, bills.values() as List)
        Long account = paid > 0.0G ? (form.initialAccountId ?: accountService.getDefaultCashAccount().id) : null

        Transaction main = null
        // Always the lower product first, as on the edit page, so that two saves with the same two products do not block each other.
        taken.toSorted { products[it].id }.each { i ->
            naming(draft, i) {
                def saved = transactionService.createTransaction(bills[i], 0.0G, bills[i].initialPayment > 0.0G ? account : null, false)
                if (i == taken[0]) main = saved      // carries the PDF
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
        String message = "Transaction #${main.id} created from bill" + (taken.size() > 1 ? " + ${taken.size() - 1} line(s)" : "") +
            (linesPaid > 1 ? ", payment of ₹${paid} put on ${linesPaid} lines" : "")
        return warnings ? "${message} — ${warnings.join(' | ')}" : message
    }

    /** One payment over the lines of the bill, from the top: a line is paid in full before the next one gets anything. Returns how many got some. */
    private static int spread(BigDecimal paid, List<Transaction> bills) {
        BigDecimal total = bills.sum { it.amount } as BigDecimal, left = paid
        if (paid > total) throw new ValidationException("The initial payment (₹${paid}) is more than the ticked lines come to with GST (₹${total}).")
        bills.each { bill ->
            bill.initialPayment = left.min(bill.amount)
            left -= bill.initialPayment
        }
        return bills.count { it.initialPayment > 0.0G } as int
    }

    private List<Integer> linesToSave(BillDraftDTO draft, BillImportForm form) {
        if (form.lines.size() > BillImportForm.mostLines(draft)) throw new ValidationException("This page does not fit the bill. Upload the bill again.")
        List<Integer> taken = form.lines.findIndexValues { it.take }*.intValue()
        if (!taken) throw new ValidationException("Tick at least one line to save.")
        taken.each { i -> naming(draft, i) { checkLine(form.lines[i], draft.lines[i]) } }
        return taken
    }

    private void checkLine(BillImportForm.Line line, LineDraft read) {
        if (line.productId == null) throw new ValidationException("Product must be selected")
        inputValidator.validateQuantity(line.quantity)
        inputValidator.validateRate(line.rate)
        if (read?.ask && !line.right) throw new ValidationException("${read.ask} Correct the line if needed, and tick 'These figures are right'.")
        if (read != null && !read.fits(line.quantity, line.rate, line.discount) && !line.right) {
            BigDecimal worth = (line.quantity * line.rate - (line.discount ?: 0.0G)).setScale(2, java.math.RoundingMode.HALF_UP)
            throw new ValidationException("${line.quantity} × ₹${line.rate}${line.discount ? " less ₹${line.discount}" : ''} is ₹${worth}, but the bill says ₹${read.taxable}. Correct the quantity, rate or discount, or tick 'These figures are right'.")
        }
    }

    /** 34.98 MT must not become 34.98 KG of stock. */
    private static void checkUnit(BillImportForm.Line line, LineDraft read, Product product) {
        String unit = line.unit?.trim()?.take(20) ?: (read?.quantity == line.quantity ? read?.unit : null)
        if (!unit || line.right || UnitOfMeasure.same(unit, product.unit)) return
        BigDecimal factor = UnitOfMeasure.factor(unit, product.unit)
        throw new ValidationException("The bill counts in ${unit}, '${product.name}' in ${product.unit}" + (factor ? ": ${line.quantity} ${unit} is ${UnitOfMeasure.plain(line.quantity * factor)} ${product.unit}" : "") +
            ". Enter quantity and rate in ${product.unit}, and tick 'These figures are right'.")
    }

    private static String nameOf(BillDraftDTO draft, int i) { "Line ${i + 1} (${i < draft.lines.size() ? draft.lines[i].rawName ?: 'no name' : 'added by you'})" }

    /** Puts the name of the line in front of a refusal. */
    private static <T> T naming(BillDraftDTO draft, int i, Closure<T> work) {
        try {
            return work.call()
        } catch (ValidationException e) {
            throw draft.lines ? new ValidationException("${nameOf(draft, i)}: ${e.message}", e) : e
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

    /** The number as typed, not as read. It comes back every financial year, and a sale may have the number of a purchase. */
    private void refuseDuplicate(Party party, BillImportForm form, LocalDate day) {
        def number = form.invoiceNumber?.trim()
        def same = number ? transactionRepository.findByCancelledAtIsNullAndInvoiceNumberIgnoreCaseAndPartyId(number, party.id).find {
            it.type == form.direction && FinancialYears.startOf(it.transactionDate.toLocalDate()) == FinancialYears.startOf(day) } : null
        if (same) throw new ValidationException("Bill ${number} of '${party.name}' is already saved as transaction #${same.id}. If the number was read wrongly, correct it.")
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
