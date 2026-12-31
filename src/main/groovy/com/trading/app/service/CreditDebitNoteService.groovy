package com.trading.app.service

import com.trading.app.entity.ledger.CreditDebitNote
import com.trading.app.entity.ledger.NoteType
import com.trading.app.entity.ledger.Transaction
import com.trading.app.entity.ledger.VoucherType
import com.trading.app.exception.InvalidTransactionException
import com.trading.app.exception.ValidationException
import com.trading.app.repository.AccountRepository
import com.trading.app.repository.CreditDebitNoteRepository
import com.trading.app.repository.PartyRepository
import com.trading.app.repository.TransactionRepository
import com.trading.app.util.InputValidator
import groovy.transform.PackageScope
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

import java.time.LocalDate

/**
 * L46c (owner-approved 2026-12-30): records a credit/debit note and posts its journal.
 *
 *   Credit Note (sales return, type=CREDIT):
 *     Dr "Sales"            — reduces income
 *     Cr party ledger       — reduces receivable / increases what we owe the buyer
 *
 *   Debit Note (purchase return, type=DEBIT):
 *     Dr party ledger       — reduces payable / increases what the supplier owes us
 *     Cr "Purchases"        — reduces expense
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

    CreditDebitNoteService(CreditDebitNoteRepository noteRepository,
                           TransactionRepository transactionRepository,
                           PartyRepository partyRepository,
                           AccountRepository accountRepository,
                           PartyLedgerAccountService partyLedgerAccountService,
                           JournalService journalService,
                           InvoiceSequenceService invoiceSequenceService,
                           FinancialYearService financialYearService,
                           InputValidator inputValidator) {
        this.noteRepository = noteRepository
        this.transactionRepository = transactionRepository
        this.partyRepository = partyRepository
        this.accountRepository = accountRepository
        this.partyLedgerAccountService = partyLedgerAccountService
        this.journalService = journalService
        this.invoiceSequenceService = invoiceSequenceService
        this.financialYearService = financialYearService
        this.inputValidator = inputValidator
    }

    @Transactional
    CreditDebitNote createNote(NoteType type,
                               Long originalTransactionId,
                               Long partyId,
                               LocalDate noteDate,
                               BigDecimal amount,
                               String reason) {
        if (type == null) throw new ValidationException("Note type is required.")
        if (noteDate == null) noteDate = LocalDate.now()
        inputValidator.validateAmount(amount)
        inputValidator.validateStringLength(reason, "Reason", 500)

        // If the user picked an original invoice, resolve it and default the party/date from it.
        Transaction original = null
        if (originalTransactionId != null) {
            original = transactionRepository.findById(originalTransactionId)
                .orElseThrow { new InvalidTransactionException("Original transaction not found: ${originalTransactionId}") }
            if (type == NoteType.CREDIT && original.transactionType?.name() != "SALE") {
                throw new ValidationException("Credit notes can only reference a SALE transaction.")
            }
            if (type == NoteType.DEBIT && original.transactionType?.name() != "PURCHASE") {
                throw new ValidationException("Debit notes can only reference a PURCHASE transaction.")
            }
            if (partyId == null) partyId = original.party?.id
        }
        if (partyId == null) throw new ValidationException("Party is required.")
        def party = partyRepository.findById(partyId)
            .orElseThrow { new InvalidTransactionException("Party not found: ${partyId}") }

        String fy = financialYearService.calculateFinancialYear(noteDate)
        if (financialYearService.getClosedFinancialYears().contains(fy)) {
            throw new ValidationException(
                "Cannot create a ${type.name().toLowerCase()} note in closed financial year ${fy}."
            )
        }

        // Separate sequence keyed per note-type + FY.
        String seqKey = "${type == NoteType.CREDIT ? 'CN' : 'DN'}-${fy}"
        Long seq = invoiceSequenceService.nextForFinancialYear(seqKey)
        String noteNumber = String.format("%s-%04d", type == NoteType.CREDIT ? "CN" : "DN", seq)

        def note = new CreditDebitNote(
            noteType: type,
            noteNumber: noteNumber,
            originalTransactionId: original?.id,
            party: party,
            noteDate: noteDate,
            amount: amount.setScale(2, java.math.RoundingMode.HALF_UP),
            reason: reason,
            financialYear: fy
        )
        def saved = noteRepository.save(note)
        postJournalForNote(saved)
        return saved
    }

    private void postJournalForNote(CreditDebitNote note) {
        def partyAccount = partyLedgerAccountService.getOrCreateForParty(note.party)
        def lines
        String narration
        if (note.noteType == NoteType.CREDIT) {
            def sales = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("Sales")
            if (sales == null) throw new ValidationException("Chart account 'Sales' not seeded.")
            lines = [
                journalService.debit (sales,        note.amount),
                journalService.credit(partyAccount, note.amount)
            ]
            narration = "Credit Note ${note.noteNumber}: ${note.reason}"
        } else {
            def purchases = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("Purchases")
            if (purchases == null) throw new ValidationException("Chart account 'Purchases' not seeded.")
            lines = [
                journalService.debit (partyAccount, note.amount),
                journalService.credit(purchases,    note.amount)
            ]
            narration = "Debit Note ${note.noteNumber}: ${note.reason}"
        }
        journalService.post(
            VoucherType.JOURNAL,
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
