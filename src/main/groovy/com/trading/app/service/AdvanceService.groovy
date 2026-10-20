package com.trading.app.service
import groovy.transform.PackageScope
import com.trading.app.exception.AdvanceBalanceException

import com.trading.app.exception.ValidationException
import com.trading.app.entity.*
import com.trading.app.entity.account.*
import com.trading.app.entity.party.*
import com.trading.app.entity.ledger.*
import com.trading.app.repository.AccountRepository
import com.trading.app.repository.PartyRepository
import com.trading.app.service.AdvanceBalanceCalculator
import java.time.LocalDate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional

/**
 * Encapsulates the advance-ledger side of transactions.
 *
 * ADVANCE SEMANTICS (FIFO Auto-Settlement):
 *   1. Party deposits advance (e.g., ₹10k customer prepayment). Stored in party.advanceReceived.
 *   2. Party creates invoice (e.g., ₹8k sale). TransactionService checks for usable advance.
 *   3. AdvanceService calculates usable advance: advanceReceived - advanceGiven (for that party/type).
 *   4. If advance exists, it can be applied to the invoice at creation or payment time.
 *   5. Once applied, advance is debited from advanceReceived and recorded as PaymentHistory (ADVANCE mode).
 *   6. Settlement rules:
 *      - For SALE txns: party's advanceReceived (they prepaid us) offsets our sale amounts.
 *      - For PURCHASE txns: party's advanceGiven (we prepaid them) offsets their purchase amounts.
 *      - Party.advanceBalance = advanceReceived - advanceGiven (signed: +ve = they owe us advance, -ve = we owe them).
 *   7. ADVANCE payments do NOT count as "real cash" for cash-flow reports — they're credit transfers.
 *      Use transaction.realCashPaid() to exclude advance payments.
 *
 * Methods:
 *  - applyAdvanceToTransaction(): FIFO consume usable advance, validate, record as PaymentHistory
 *  - reverseAdvanceOnTransaction(): Undo an advance application, restore balance
 *
 * @Transactional(MANDATORY) enforces that callers (TransactionService / PaymentService)
 * already opened a transaction — fails fast instead of silently auto-committing.
 */
@Service
class AdvanceService {

    @PackageScope final AdvanceBalanceCalculator advanceBalanceCalculator
    @PackageScope final PartyRepository partyRepository
    @PackageScope final PaymentService paymentService
    @PackageScope final JournalService journalService
    @PackageScope final PartyLedgerAccountService partyLedgerAccountService
    @PackageScope final AccountRepository accountRepository
    @PackageScope final com.trading.app.repository.JournalEntryRepository journalEntryRepository

    AdvanceService(AdvanceBalanceCalculator advanceBalanceCalculator, PartyRepository partyRepository, PaymentService paymentService,
                   JournalService journalService, PartyLedgerAccountService partyLedgerAccountService,
                   AccountRepository accountRepository, com.trading.app.repository.JournalEntryRepository journalEntryRepository) {
        this.advanceBalanceCalculator = advanceBalanceCalculator
        this.partyRepository = partyRepository
        this.paymentService = paymentService
        this.journalService = journalService
        this.partyLedgerAccountService = partyLedgerAccountService
        this.accountRepository = accountRepository
        this.journalEntryRepository = journalEntryRepository
    }

    /**
     * Apply an advance amount to a transaction. Validates against the party's usable
     * advance and the transaction's remaining balance, records the application as a PaymentHistory entry,
     * then debits the advance balance. Order matters: record payment FIRST so advance debit doesn't orphan.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    void applyAdvanceToTransaction(Transaction transaction, BigDecimal advanceAmount) {
        // Pessimistic write lock prevents lost updates from concurrent balance modifications
        def party = partyRepository.findByIdForUpdate(transaction.party.id)
            .orElseThrow { new ValidationException("Party not found") }

        BigDecimal usableAdvance = advanceBalanceCalculator.calculateUsableAdvance(party, transaction.type.toString())
        BigDecimal alreadyPaid = transaction.realCashPaid()
        BigDecimal remaining = transaction.amount - alreadyPaid

        if (advanceAmount > usableAdvance) {
            throw new ValidationException(
                "Advance amount (₹${advanceAmount}) exceeds ${party.name}'s available advance of ₹${usableAdvance}. " +
                "Reduce the advance applied, or record more advance for this party first."
            )
        }
        if (advanceAmount > remaining) {
            throw new ValidationException(
                "Advance amount (₹${advanceAmount}) exceeds the unpaid balance of this transaction (₹${remaining}). " +
                "This transaction only needs ₹${remaining} more to be fully paid."
            )
        }

        // CRITICAL ORDER: Record payment FIRST (step 1), then debit advance (step 2)
        // If step 2 fails, at least step 1 is persisted; reversing step 1 is cleaner than orphaning advance
        paymentService.addPaymentRecord(transaction, advanceAmount, transaction.transactionDate.toLocalDate(), "ADVANCE", null, "Paid from advance balance")

        advanceBalanceCalculator.consumeForTransaction(party, transaction.type.name(), advanceAmount)
        partyRepository.save(party)

        postAdvanceApplicationJournal(transaction, advanceAmount)
    }

    /**
     * Post the double-entry for applying a prepaid advance to a specific invoice.
     * This reclassifies the advance liability/asset into the party's debtor/creditor ledger.
     *
     *   SALE     — Dr Customer Advances (liability ↓) / Cr Debtor (party ledger ↓)
     *   PURCHASE — Dr Creditor (party ledger ↓)       / Cr Supplier Advances (asset ↓)
     *
     * Idempotent via sourceRef "advance:${txId}" (one advance per transaction, enforced
     * at PaymentService.addPaymentToTransaction and by payment-history validation).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    void postAdvanceApplicationJournal(Transaction transaction, BigDecimal amount) {
        if (amount == null || amount.signum() <= 0) return
        def ref = "advance:${transaction.id}" as String
        if (!journalEntryRepository.findBySourceRef(ref).isEmpty()) return   // idempotent
        def partyLedger = partyLedgerAccountService.getOrCreateForParty(transaction.party)
        String advanceAccountName = (transaction.type == TransactionType.SALE) ? "Customer Advances" : "Supplier Advances"
        def advanceLedger = accountRepository.findAll().find { it.isSystem && it.accountHolderName == advanceAccountName }
        if (advanceLedger == null) {
            throw new ValidationException(
                "Chart of accounts not seeded: '${advanceAccountName}' missing. Restart app to run ChartOfAccountsSeeder."
            )
        }
        def lines = (transaction.type == TransactionType.SALE)
            ? [ journalService.debit (advanceLedger, amount), journalService.credit(partyLedger,   amount) ]
            : [ journalService.debit (partyLedger,  amount),  journalService.credit(advanceLedger, amount) ]
        journalService.post(
            VoucherType.JOURNAL,
            transaction.transactionDate.toLocalDate(),
            "Advance applied to ${transaction.invoiceNumber ?: ('#' + transaction.id)} — ${transaction.party.name}",
            lines,
            null,
            ref,
            transaction.financialYear
        )
    }

    /** Delete the advance-application journal for a transaction. Safe no-op if absent. */
    @Transactional(propagation = Propagation.MANDATORY)
    void deleteAdvanceApplicationJournal(Long transactionId) {
        journalService.deleteBySourceRef("advance:${transactionId}" as String)
    }

    /**
     * Reverse an advance that was previously applied. Restores the party's advance
     * balance and persists the change. Caller is responsible for removing the
     * corresponding PaymentHistory entry (where applicable).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    void reverseAdvanceOnTransaction(Party party, TransactionType type, BigDecimal amount) {
        // Pessimistic write lock prevents lost updates from concurrent balance modifications
        def lockedParty = partyRepository.findByIdForUpdate(party.id)
            .orElseThrow { new ValidationException("Party not found") }
        advanceBalanceCalculator.reverseConsumption(lockedParty, type.name(), amount)
        partyRepository.save(lockedParty)
    }
}
