package com.trading.app.service

import com.trading.app.entity.ledger.CreditDebitNote
import com.trading.app.entity.ledger.NoteType
import com.trading.app.entity.ledger.Transaction
import com.trading.app.entity.ledger.TransactionType
import com.trading.app.entity.ledger.VoucherType
import com.trading.app.exception.InvalidTransactionException
import com.trading.app.exception.ValidationException
import com.trading.app.repository.AccountRepository
import com.trading.app.repository.CreditDebitNoteRepository
import com.trading.app.repository.PartyRepository
import com.trading.app.repository.TransactionRepository
import com.trading.app.util.FinancialYears
import com.trading.app.util.InputValidator
import groovy.transform.PackageScope
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

import java.time.LocalDate

/**
 * L46c (owner-approved 2026-12-30): records a credit/debit note and posts its journal.
 *
 *   Credit Note (sales return, type=CREDIT):
 *     Dr "Sales"            — reduces income
 *     Dr "GST Output"       — reduces the GST collected by the note's share of the bill's GST
 *     Cr party ledger       — reduces receivable / increases what we owe the buyer
 *
 *   Debit Note (purchase return, type=DEBIT):
 *     Dr party ledger       — reduces payable / increases what the supplier owes us
 *     Cr "GST Input"        — reduces the GST paid in the same way
 *     Cr "Purchases"        — reduces expense
 *
 * A note without a bill has no GST share. Returned goods (quantity > 0) go into or out of stock through
 * InventoryService.recalculate, which posts "stockReturn:<note id>".
 * A note on a whole bill, or several that add up to it, undoes every ledger of that bill exactly.
 *
 * Numbering is separate from invoice counters: CN-/DN- series keyed per FY via
 * InvoiceSequenceService using a distinct FY string ("CN-2026-27" / "DN-2026-27").
 */
@Service
class CreditDebitNoteService {

    @PackageScope final CreditDebitNoteRepository noteRepository
    @PackageScope final TransactionRepository transactionRepository
    @PackageScope final PartyRepository partyRepository
    @PackageScope final AccountRepository accountRepository
    @PackageScope final PartyLedgerAccountService partyLedgerAccountService
    @PackageScope final JournalService journalService
    @PackageScope final InvoiceSequenceService invoiceSequenceService
    @PackageScope final FinancialYearService financialYearService
    @PackageScope final InputValidator inputValidator
    @PackageScope final BalanceCalculator balanceCalculator
    @Autowired InventoryService inventoryService

    CreditDebitNoteService(CreditDebitNoteRepository noteRepository,
                           TransactionRepository transactionRepository,
                           PartyRepository partyRepository,
                           AccountRepository accountRepository,
                           PartyLedgerAccountService partyLedgerAccountService,
                           JournalService journalService,
                           InvoiceSequenceService invoiceSequenceService,
                           FinancialYearService financialYearService,
                           InputValidator inputValidator,
                           BalanceCalculator balanceCalculator) {
        this.noteRepository = noteRepository
        this.transactionRepository = transactionRepository
        this.partyRepository = partyRepository
        this.accountRepository = accountRepository
        this.partyLedgerAccountService = partyLedgerAccountService
        this.journalService = journalService
        this.invoiceSequenceService = invoiceSequenceService
        this.financialYearService = financialYearService
        this.inputValidator = inputValidator
        this.balanceCalculator = balanceCalculator
    }

    @Transactional
    CreditDebitNote createNote(NoteType type,
                               Long originalTransactionId,
                               Long partyId,
                               LocalDate noteDate,
                               BigDecimal amount,
                               String reason,
                               BigDecimal quantity = null) {
        if (type == null) throw new ValidationException("Note type is required.")
        if (noteDate == null) noteDate = LocalDate.now()
        inputValidator.validateAmount(amount)
        inputValidator.validateStringLength(reason, "Reason", 500)

        // If the user picked an original invoice, resolve it and default the party/date from it.
        Transaction original = null
        if (originalTransactionId != null) {
            original = transactionRepository.findById(originalTransactionId)
                .orElseThrow { new InvalidTransactionException("Original transaction not found: ${originalTransactionId}") }
            if (type == NoteType.CREDIT && original.type != TransactionType.SALE) {
                throw new ValidationException("Credit notes can only reference a SALE transaction.")
            }
            if (type == NoteType.DEBIT && original.type != TransactionType.PURCHASE) {
                throw new ValidationException("Debit notes can only reference a PURCHASE transaction.")
            }
            if (partyId == null) partyId = original.party?.id
            if (partyId != original.party?.id) {
                throw new ValidationException("The note must be for '${original.party?.name}', the party on the bill.")
            }
            if (noteDate.isBefore(original.transactionDate.toLocalDate())) {
                throw new ValidationException("Note date ${noteDate} cannot be before the bill date ${original.transactionDate.toLocalDate()}.")
            }
        }
        if (partyId == null) throw new ValidationException("Party is required.")
        // Locked: the party's balance changes with the note, and two notes must not both use up the same bill.
        def party = partyRepository.findByIdForUpdate(partyId)
            .orElseThrow { new InvalidTransactionException("Party not found: ${partyId}") }
        if (original != null) {
            original = transactionRepository.findByIdWithPaymentsForUpdate(original.id).get()
            if (original.cancelledAt != null) throw new ValidationException("This bill is cancelled, so no note can be given on it.")
        }
        amount = amount.setScale(2, java.math.RoundingMode.HALF_UP)
        def earlier = original == null ? [] : noteRepository.findByOriginalTransactionId(original.id)
        BigDecimal noted = earlier.sum { it.amount } ?: 0.0G
        boolean usesUpBill = false
        if (original != null) {
            BigDecimal left = original.amount - noted
            usesUpBill = amount == left
            if (amount > left) {
                throw new ValidationException("Note of ₹${amount} is more than the ₹${left} of bill ${original.invoiceNumber ?: '#' + original.id} not yet covered by notes.")
            }
        }

        String fy = financialYearService.calculateFinancialYear(noteDate)
        if (financialYearService.isClosed(fy)) {
            throw new ValidationException(
                "Cannot create a ${type.name().toLowerCase()} note in closed financial year ${fy}."
            )
        }

        quantity = quantity ?: 0.0G
        if (quantity.signum() != 0) checkReturnedGoods(quantity, original, earlier)
        def closedBefore = quantity.signum() > 0 ? inventoryService.closedYearCosts(original.product) : [:]

        // Separate sequence keyed per note-type + FY.
        String seqKey = "${type == NoteType.CREDIT ? 'CN' : 'DN'}-${fy}"
        Long seq = invoiceSequenceService.nextForFinancialYear(seqKey)
        String noteNumber = String.format("%s-%04d", type == NoteType.CREDIT ? "CN" : "DN", seq)

        // The note that uses up the bill takes all that is left of its GST and round-off: the bill may have been
        // corrected since the earlier notes, and notes from before V12 carry no GST.
        BigDecimal gstLeft = (original?.gstAmount ?: 0.0G) - (earlier.sum { it.gstAmount } ?: 0.0G)
        BigDecimal roundOffLeft = (original?.roundOff ?: 0.0G) - (earlier.sum { it.roundOff } ?: 0.0G)
        def note = new CreditDebitNote(
            noteType: type,
            noteNumber: noteNumber,
            originalTransactionId: original?.id,
            party: party,
            noteDate: noteDate,
            amount: amount,
            gstAmount: usesUpBill ? gstLeft : shareOf(original?.gstAmount, original, noted, amount).min(gstLeft).max(0.0G),
            roundOff: usesUpBill ? roundOffLeft : shareOf(original?.roundOff, original, noted, amount),
            quantity: quantity,
            reason: reason,
            financialYear: fy
        )
        def saved = noteRepository.saveAndFlush(note)
        postJournalForNote(saved)
        if (quantity.signum() > 0) inventoryService.recalculate(original.product, closedBefore)
        balanceCalculator.recalculatePartyBalance(party, transactionRepository.findByPartyId(party.id))
        partyRepository.save(party)
        return saved
    }

    /** Section 34(2) CGST Act: a note changes the GST of a bill only up to 30 November after the bill's year. The owner is told; the accountant decides. */
    @Transactional(readOnly = true)
    String lateGstWarning(CreditDebitNote note) {
        if (note.originalTransactionId == null || note.gstAmount.signum() == 0) return null
        LocalDate billDate = transactionRepository.findById(note.originalTransactionId).get().transactionDate.toLocalDate()
        LocalDate lastDay = FinancialYears.startOf(billDate).plusYears(1).withMonth(11).withDayOfMonth(30)
        if (!note.noteDate.isAfter(lastDay)) return null
        return "Note ${note.noteNumber} takes back ₹${note.gstAmount} of GST, but the last day for that was ${lastDay.format(java.time.format.DateTimeFormatter.ofPattern('d MMM yyyy'))} (bill of ${FinancialYears.labelOf(billDate)}). Ask your accountant before you file the GST return."
    }

    private void checkReturnedGoods(BigDecimal quantity, Transaction original, List<CreditDebitNote> earlier) {
        if (original?.product == null) throw new ValidationException("Pick the bill the returned goods were on.")
        inputValidator.validateQuantity(quantity)
        String unit = original.product.unit ?: ''
        BigDecimal left = original.quantity - (earlier.sum { it.quantity } ?: 0.0G)
        if (quantity > left) throw new ValidationException("Only ${left} ${unit} of this bill can still be returned; you entered ${quantity}.")
        if (original.type == TransactionType.PURCHASE) {
            BigDecimal onHand = inventoryService.getQuantity(original.product)
            if (quantity > onHand) throw new ValidationException("Only ${onHand} ${unit} of '${original.product.name}' is in stock, so ${quantity} cannot go back to the supplier.")
        }
    }

    // The note's share of a part of the bill (GST, round-off), counted from the first note on so that rounding never adds up.
    private static BigDecimal shareOf(BigDecimal part, Transaction bill, BigDecimal noted, BigDecimal amount) {
        if (!part || !bill?.amount) return 0.0G
        Closure upTo = { BigDecimal covered -> (part * covered).divide(bill.amount, 2, java.math.RoundingMode.HALF_UP) }
        return upTo(noted + amount) - upTo(noted)
    }

    private void postJournalForNote(CreditDebitNote note) {
        boolean credit = note.noteType == NoteType.CREDIT
        def partyAccount = partyLedgerAccountService.getOrCreateForParty(note.party)
        // What the note takes back from each ledger of the bill; the party gets the sum.
        Map<String, BigDecimal> parts = [
            (credit ? 'Sales' : 'Purchases')     : note.amount - note.gstAmount - note.roundOff,
            (credit ? 'GST Output' : 'GST Input'): note.gstAmount,
            'Round Off'                          : note.roundOff
        ]
        def lines = [credit ? journalService.credit(partyAccount, note.amount) : journalService.debit(partyAccount, note.amount)]
        parts.findAll { it.value.signum() != 0 }.each { String name, BigDecimal part ->
            def ledger = accountRepository.findFirstByIsSystemTrueAndAccountHolderName(name)
            if (ledger == null) throw new ValidationException("Chart account '${name}' not seeded.")
            lines << (credit == (part.signum() > 0) ? journalService.debit(ledger, part.abs()) : journalService.credit(ledger, part.abs()))
        }
        String narration = "${credit ? 'Credit' : 'Debit'} Note ${note.noteNumber}: ${note.reason}"
        journalService.post(
            note.noteType == NoteType.CREDIT ? VoucherType.CREDIT_NOTE : VoucherType.DEBIT_NOTE,
            note.noteDate,
            narration,
            lines,
            note.noteNumber,
            "note:${note.id}" as String,
            note.financialYear
        )
    }

    @Transactional(readOnly = true)
    List<CreditDebitNote> listAll() {
        noteRepository.findAllByOrderByNoteDateDescIdDesc()
    }

    @Transactional(readOnly = true)
    List<CreditDebitNote> listByType(NoteType type) {
        noteRepository.findByNoteTypeOrderByNoteDateDescIdDesc(type)
    }
}
