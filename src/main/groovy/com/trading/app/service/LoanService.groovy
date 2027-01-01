package com.trading.app.service

import com.trading.app.entity.account.Account
import com.trading.app.entity.account.AccountType
import com.trading.app.entity.ledger.JournalEntry
import com.trading.app.entity.ledger.JournalLine
import com.trading.app.entity.ledger.VoucherType
import com.trading.app.exception.ValidationException
import com.trading.app.repository.AccountRepository
import com.trading.app.repository.JournalEntryRepository
import com.trading.app.util.FinancialYears
import com.trading.app.util.InputValidator
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

import java.math.RoundingMode
import java.time.LocalDate

/**
 * Loan money received and repaid. There is no table of its own: the voucher is the record.
 *
 *   Received:  Dr Bank            / Cr Loan
 *   Repaid:    Dr Loan (principal), Dr Interest Paid (interest) / Cr Bank
 *
 * The loan account's balance picks both up through JournalLineRepository.sumJournalOnlyMovements.
 *
 * Correcting an entry reverses its voucher on the voucher's own date and posts the right one, like a corrected bill.
 * Deleting reverses it today, like a deleted receipt or transfer. Nothing in a closed year changes.
 */
@Service
class LoanService {

    private static final String RECEIVED = "loanReceive:"
    private static final String REPAID = "loanRepay:"

    private final AccountService accountService
    private final AccountRepository accountRepository
    private final JournalService journalService
    private final JournalEntryRepository journalEntryRepository
    private final FinancialYearService financialYearService
    private final InputValidator inputValidator

    LoanService(AccountService accountService, AccountRepository accountRepository, JournalService journalService,
                JournalEntryRepository journalEntryRepository, FinancialYearService financialYearService, InputValidator inputValidator) {
        this.accountService = accountService
        this.accountRepository = accountRepository
        this.journalService = journalService
        this.journalEntryRepository = journalEntryRepository
        this.financialYearService = financialYearService
        this.inputValidator = inputValidator
    }

    /** @param replaces the entry this one corrects, or null for a new one */
    @Transactional
    void receive(Long loanId, Long bankId, BigDecimal amount, LocalDate date, String remarks, Long replaces = null) {
        amount = money(amount)
        if (amount.signum() <= 0) throw new ValidationException("Amount received must be greater than zero.")
        def (Account loan, Account bank) = accounts(loanId, bankId, "Loan received", replaces)
        Account corrected = replaces == null ? null : reverse(replaces, RECEIVED, null)
        post(loan, VoucherType.RECEIPT, date, "${RECEIVED}${loan.id}:${date}:${amount}", remarks ?: defaultNote(true, loan),
             [journalService.debit(bank, amount), journalService.credit(loan, amount)])
        requireNotOverpaid(corrected)
    }

    /** @param replaces the entry this one corrects, or null for a new one */
    @Transactional
    void repay(Long loanId, Long bankId, BigDecimal principal, BigDecimal interest, LocalDate date, String remarks, Long replaces = null) {
        principal = money(principal)
        interest = money(interest)
        if (principal.signum() < 0 || interest.signum() < 0) throw new ValidationException("Principal and interest must be non-negative.")
        if (principal.signum() == 0 && interest.signum() == 0) throw new ValidationException("At least one of principal or interest must be > 0.")
        def (Account loan, Account bank) = accounts(loanId, bankId, "Loan repayment", replaces)
        Account interestLedger = accountService.findSystemAccount("Interest Paid")
        if (interest.signum() > 0 && interestLedger == null) throw new ValidationException("Interest Paid chart account missing — restart app to seed.")
        if (replaces != null) reverse(replaces, REPAID, null)

        BigDecimal owed = accountService.computeBalance(loan)
        if (principal > owed)
            throw new ValidationException("Principal ₹${principal} is more than the ₹${owed} still owed on '${loan.accountHolderName}'. Enter the extra as interest if it was a charge.")
        def lines = []
        if (principal.signum() > 0) lines << journalService.debit(loan, principal)
        if (interest.signum() > 0) lines << journalService.debit(interestLedger, interest)
        lines << journalService.credit(bank, principal + interest)
        post(loan, VoucherType.PAYMENT, date, "${REPAID}${loan.id}:${date}:${principal}:${interest}", remarks ?: defaultNote(false, loan), lines)
    }

    @Transactional
    void delete(Long entryId) {
        requireNotOverpaid(reverse(entryId, null, LocalDate.now()))
    }

    /** What the list and the forms show, newest first. */
    @Transactional(readOnly = true)
    List<Map> entries() { journalEntryRepository.findLiveLoanEntries().collect { describe(it) } }

    @Transactional(readOnly = true)
    Map entry(Long id) { describe(find(id, null)) }

    private Map describe(JournalEntry entry) {
        boolean received = entry.sourceRef.startsWith(RECEIVED)
        def part = { Closure<Boolean> wanted -> entry.lines.find { JournalLine line -> wanted(line.account) } }
        JournalLine loanLine = part { it.type == AccountType.LIABILITY }
        JournalLine bankLine = part { it.type in [AccountType.CASH, AccountType.BANK] }
        JournalLine interestLine = part { it.type == null }
        // An interest-only repayment has no line on the loan, so the loan is read from the reference.
        Account loan = loanLine?.account ?: accountRepository.findById(loanIdOf(entry)).orElse(null)
        [id: entry.id, received: received, date: entry.entryDate, loan: loan, bank: bankLine.account,
         amount: bankLine.debit + bankLine.credit, principal: loanLine == null ? 0.0G : loanLine.debit + loanLine.credit,
         interest: interestLine?.debit ?: 0.0G,
         remarks: loan != null && entry.narration == defaultNote(received, loan) ? null : entry.narration]
    }

    private static Long loanIdOf(JournalEntry entry) { entry.sourceRef.split(':')[1] as Long }

    private static String defaultNote(boolean received, Account loan) {
        (received ? "Loan received: ${loan.accountHolderName}" : "EMI on ${loan.accountHolderName}") as String
    }

    private static BigDecimal money(BigDecimal amount) { (amount ?: 0.0G).setScale(2, RoundingMode.HALF_UP) }   // 1000 and 1000.00 are the same

    private List<Account> accounts(Long loanId, Long bankId, String flow, Long replaces) {
        def loan = accountService.getById(loanId)
        if (loan.type != AccountType.LIABILITY) throw new ValidationException("Selected loan account is not a LIABILITY account.")
        if (loan.active == false) throw new ValidationException("Loan '${loan.accountHolderName}' is hidden.")
        def bank = AccountService.requireMoneyAccount(accountService.getById(bankId), flow)
        // In id order, so that two corrections that swap the same two loans cannot wait for each other.
        def locked = ([loan.id] + (replaces == null ? [] : [loanIdOf(find(replaces, null))])).toSet().sort().collectEntries { [it, lock(it)] }
        return [locked[loan.id], bank]
    }

    private Account lock(Long loanId) {
        accountRepository.findByIdForUpdate(loanId).orElseThrow { new ValidationException("The loan account of this entry no longer exists.") }
    }

    private JournalEntry find(Long entryId, String kind) {
        def entry = journalEntryRepository.findLiveLoanEntries().find { it.id == entryId }
        if (entry == null || (kind != null && !entry.sourceRef.startsWith(kind)))
            throw new ValidationException("This loan entry no longer exists. It was corrected or deleted in the meantime.")
        return entry
    }

    /** Takes one entry back, on the given date or (null) on its own, and returns its loan. */
    private Account reverse(Long entryId, String kind, LocalDate date) {
        Account loan = lock(loanIdOf(find(entryId, kind)))
        def entry = find(entryId, kind)      // again, now that nobody else can change this loan
        journalService.requireOpenYear(entry.sourceRef, "This loan entry of ${entry.entryDate}")
        def hidden = (entry.lines*.account + loan).find { it.active == false }
        if (hidden) throw new ValidationException("'${hidden.accountHolderName}' is hidden, so its entries can no longer be changed.")
        date = date ?: entry.entryDate
        journalService.reverseBySourceRef(entry.sourceRef, date, FinancialYears.labelOf(date))
        return loan
    }

    private void post(Account loan, VoucherType type, LocalDate date, String sourceRef, String narration, List<JournalLine> lines) {
        inputValidator.validateStringLength(narration, "Note", 500)
        String fy = financialYearService.calculateFinancialYear(date)
        if (financialYearService.isClosed(fy)) throw new ValidationException("Cannot record loan money in closed financial year ${fy}.")
        // Same loan, date and amounts again: most likely the form was sent twice.
        if (journalEntryRepository.findLiveLoanEntries().any { it.sourceRef == sourceRef })
            throw new ValidationException("An identical ${type == VoucherType.RECEIPT ? 'receipt' : 'repayment'} has already been posted for this loan on ${date}. Change amount or date to record another.")
        journalService.post(type, date, narration, lines, null, sourceRef, fy)
    }

    // A receipt that was lowered or taken out must not leave more repaid than was borrowed.
    private void requireNotOverpaid(Account loan) {
        if (loan == null) return
        BigDecimal owed = accountService.computeBalance(loan)
        if (owed.signum() < 0)
            throw new ValidationException("₹${owed.abs()} more than that is already repaid on '${loan.accountHolderName}'. Correct or delete the repayments first.")
    }
}
