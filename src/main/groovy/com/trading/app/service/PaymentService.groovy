package com.trading.app.service
import groovy.transform.PackageScope
import com.trading.app.exception.InvalidTransactionException
import com.trading.app.exception.ValidationException

import com.trading.app.dto.AdvanceReversal
import com.trading.app.entity.*
import com.trading.app.entity.account.*
import com.trading.app.entity.party.*
import com.trading.app.entity.ledger.*
import com.trading.app.repository.*
import com.trading.app.service.AdvanceBalanceCalculator
import com.trading.app.service.BalanceCalculator
import com.trading.app.util.InputValidator
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Lazy
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate

/**
 * Payment lifecycle for transactions:
 *  - add a payment to an existing transaction (CASH/CHEQUE/ONLINE/BANK_TRANSFER/ADVANCE)
 *  - delete a single payment
 *  - clear all payments
 *  - low-level addPaymentRecord helper (no @Transactional, runs inside caller's tx)
 *
 * Advance-ledger reversals route through AdvanceService so the advance-ledger concern
 * is centralized in one place.
 */
@Service
class PaymentService {

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class)

    @PackageScope final TransactionRepository transactionRepository
    @PackageScope final PaymentHistoryRepository paymentHistoryRepository
    @PackageScope final PartyRepository partyRepository
    @PackageScope final AccountService accountService
    @PackageScope final BalanceCalculator balanceCalculator
    @PackageScope final AdvanceBalanceCalculator advanceBalanceCalculator
    @PackageScope final InputValidator inputValidator
    @PackageScope final JournalService journalService
    @PackageScope final PartyLedgerAccountService partyLedgerAccountService
    // @Lazy breaks the AdvanceService → PaymentService → AdvanceService cycle;
    // the proxy is only resolved on first call, by which time Spring has wired both.
    @Autowired @Lazy AdvanceService advanceService
    @Autowired @Lazy FinancialYearService financialYearService

    PaymentService(TransactionRepository transactionRepository, PaymentHistoryRepository paymentHistoryRepository, PartyRepository partyRepository, AccountService accountService, BalanceCalculator balanceCalculator, AdvanceBalanceCalculator advanceBalanceCalculator, InputValidator inputValidator, JournalService journalService, PartyLedgerAccountService partyLedgerAccountService) {
        this.transactionRepository = transactionRepository
        this.paymentHistoryRepository = paymentHistoryRepository
        this.partyRepository = partyRepository
        this.accountService = accountService
        this.balanceCalculator = balanceCalculator
        this.advanceBalanceCalculator = advanceBalanceCalculator
        this.inputValidator = inputValidator
        this.journalService = journalService
        this.partyLedgerAccountService = partyLedgerAccountService
    }

    private static final Set<String> VALID_PAYMENT_MODES = ["CASH", "CHEQUE", "ONLINE", "BANK_TRANSFER", "ADVANCE"] as Set

    /**
     * Add a payment to an existing transaction.
     * For ADVANCE mode, adjusts party's advance balance. For other modes, links account.
     * All operations (payment creation, advance adjustment, balance recalculation) are atomic.
     */
    @Transactional
    Transaction addPaymentToTransaction(Long transactionId,
                                        BigDecimal amount,
                                        String mode = "CASH",
                                        String referenceNumber = "",
                                        String remarks = "",
                                        Long accountId = null,
                                        LocalDate paymentDate = null) {
        // Pessimistic write lock — prevents lost updates from concurrent payment writes.
        // CRITICAL: Lock Party FIRST, then Transaction to prevent deadlock.
        // (TransactionService.createTransaction() locks Party→Transaction; we must match that order.)
        def transaction = transactionRepository.findById(transactionId)
            .orElseThrow { new InvalidTransactionException("Transaction not found") }

        // Lock party first (consistent lock ordering)
        def party = partyRepository.findByIdForUpdate(transaction.party.id)
            .orElseThrow { new InvalidTransactionException("Party not found") }

        // Now lock the transaction
        def lockedTransaction = transactionRepository.findByIdWithPaymentsForUpdate(transactionId)
            .orElseThrow { new InvalidTransactionException("Transaction not found") }

        // An invoice from a closed year can still be paid: the payment is its own voucher in the
        // year it is made (last year's dues collected this year). Only the payment date's FY must be open.
        LocalDate date = validatePaymentDate(paymentDate ?: LocalDate.now(), lockedTransaction)

        inputValidator.validateAmount(amount)
        if (!VALID_PAYMENT_MODES.contains(mode))
            throw new ValidationException("Invalid payment mode: ${mode}. Must be one of ${VALID_PAYMENT_MODES}")
        if (amount > lockedTransaction.dueAmount) {
            if (mode == "ADVANCE") {
                throw new ValidationException(
                    "Advance amount (₹${amount}) exceeds the unpaid balance of this transaction (₹${lockedTransaction.dueAmount}). " +
                    "This transaction only needs ₹${lockedTransaction.dueAmount} more to be fully paid."
                )
            }
            throw new ValidationException("Payment amount (₹${amount}) exceeds due amount (₹${lockedTransaction.dueAmount})")
        }
        if (mode == "ADVANCE" && lockedTransaction.paymentHistory?.any { it.paymentMode == PaymentMode.ADVANCE })
            throw new ValidationException("This transaction already has an advance payment")
        if (mode == "ADVANCE") {
            BigDecimal usableAdvance = advanceBalanceCalculator.calculateUsableAdvance(party, lockedTransaction.type.toString())
            if (amount > usableAdvance) {
                throw new ValidationException(
                    "Advance amount (₹${amount}) exceeds ${party.name}'s available advance of ₹${usableAdvance}. " +
                    "Reduce the advance applied, or record more advance for this party first."
                )
            }
        }
        if (mode != "ADVANCE" && accountId == null)
            throw new ValidationException("Cash/cheque/online payments require an account selection.")

        def selectedAccount = (mode != "ADVANCE" && accountId != null) ? accountService.getById(accountId) : null
        if (selectedAccount?.type == com.trading.app.entity.account.AccountType.LIABILITY)
            throw new ValidationException(
                "Invoice payments cannot be booked against a LIABILITY account ('${selectedAccount.accountHolderName}'). " +
                "Pick a Cash or Bank account.")

        def payment = new PaymentHistory(
            transaction    : lockedTransaction,
            amount         : amount,
            paymentDate    : date,
            paymentMode    : mode,
            referenceNumber: referenceNumber,
            remarks        : remarks ?: "Additional payment",
            account        : selectedAccount
        )
        // Cascade=ALL on the @OneToMany handles the INSERT at flush time.
        // paymentHistory is Set<PaymentHistory> with id-based equals (see PaymentHistory.equals),
        // so even if a future caller saves + adds, the dedupe is automatic.
        lockedTransaction.paymentHistory.add(payment)

        if (mode == "ADVANCE") {
            advanceBalanceCalculator.consumeForTransaction(party, lockedTransaction.type.name(), amount)
            partyRepository.save(party)
        }

        lockedTransaction.updatePaymentState()
        def transactions = transactionRepository.findByPartyId(party.id)
        balanceCalculator.recalculatePartyBalance(party, transactions)
        partyRepository.save(party)
        def savedTxn = transactionRepository.save(lockedTransaction)

        // Pass the just-added PaymentHistory id so the journal sourceRef is per-payment,
        // allowing deletePayment to clean exactly that entry without touching the Sale voucher.
        Long newPaymentId = payment.id
        postJournalForAdditionalPayment(savedTxn, amount, mode, selectedAccount, newPaymentId, date)
        return savedTxn
    }

    // The date money actually moved (cheque / bank date), not the day it was typed in: never in the
    // future, never before the invoice, never inside a financial year that is already closed.
    private LocalDate validatePaymentDate(LocalDate date, Transaction tx) {
        if (date.isAfter(LocalDate.now()))
            throw new ValidationException("Payment date ${date} cannot be in the future.")
        LocalDate invoiceDate = tx.transactionDate?.toLocalDate()
        if (invoiceDate != null && date.isBefore(invoiceDate))
            throw new ValidationException("Payment date ${date} cannot be before the invoice date ${invoiceDate}.")
        String fy = financialYearService.calculateFinancialYear(date)
        if (financialYearService.getClosedFinancialYears().contains(fy))
            throw new ValidationException("Payment date ${date} falls in closed financial year ${fy}.")
        return date
    }

    // Dual-write: mirror an additional (non-initial) payment on an existing invoice as
    // a balanced JournalEntry.
    //
    //   SALE payment     → Dr <bank-or-cash>   / Cr Debtor(party)
    //   PURCHASE payment → Dr Creditor(party)  / Cr <bank-or-cash>
    //   ADVANCE mode     → delegates to AdvanceService (Dr/Cr Customer/Supplier Advances
    //                      vs party ledger; sourceRef = "advance:${txId}")
    private void postJournalForAdditionalPayment(Transaction tx, BigDecimal amount, String mode, Account account, Long paymentId, LocalDate date) {
        if ("ADVANCE" == mode) {
            advanceService.postAdvanceApplicationJournal(tx, amount, date)
            return
        }
        if (account == null) return
        def partyLedger = partyLedgerAccountService.getOrCreateForParty(tx.party)
        def lines = (tx.type == TransactionType.SALE)
            ? [ journalService.debit (account,     amount),
                journalService.credit(partyLedger, amount) ]
            : [ journalService.debit (partyLedger, amount),
                journalService.credit(account,     amount) ]
        journalService.post(
            VoucherType.PAYMENT,
            date,
            "Payment on ${tx.invoiceNumber ?: ('#' + tx.id)} — ${tx.party.name}",
            lines,
            null,
            "payment:${paymentId}" as String,
            com.trading.app.util.FinancialYears.labelOf(date)   // a payment belongs to the FY it was made in
        )
    }

    /**
     * Delete a single payment from a transaction.
     * For ADVANCE payments, returns reversal info (caller handles the advance reversal).
     * All operations are atomic: payment deletion, balance recalculation.
     * Advance reversal delegated to caller to break AdvanceService ↔ PaymentService cycle.
     */
    @Transactional
    Optional<AdvanceReversal> deletePayment(Long transactionId, Long paymentId) {
        // Load all three entities explicitly — avoids lazy-collection and proxy issues
        def transaction = transactionRepository.findById(transactionId)
            .orElseThrow { new InvalidTransactionException("Transaction not found") }

        def payment = paymentHistoryRepository.findById(paymentId)
            .orElseThrow { new InvalidTransactionException("Payment not found") }
        if (payment.transaction?.id != transactionId)
            throw new ValidationException("Payment ${paymentId} does not belong to transaction ${transactionId}")
        // A payment is locked by the year it was made in, not by its invoice's year.
        LocalDate lockDate = payment.paymentDate ?: transaction.transactionDate?.toLocalDate()
        if (lockDate != null) {
            String fy = financialYearService.calculateFinancialYear(lockDate)
            if (financialYearService.getClosedFinancialYears().contains(fy))
                throw new InvalidTransactionException("Cannot delete a payment dated ${lockDate}: financial year ${fy} is closed.")
        }
        def party = partyRepository.findById(transaction.party.id)
            .orElseThrow { new InvalidTransactionException("Party not found") }

        def reversal = null
        if (payment.paymentMode == PaymentMode.ADVANCE) {
            reversal = new AdvanceReversal(party, transaction.type, payment.amount)
        }

        // Journal for additional payments uses sourceRef "payment:${paymentId}"; the
        // Sale/Purchase voucher's initial-payment leg is embedded in sourceRef
        // "transaction:${transactionId}"; the TransactionService.deletePayment / clearAllPayments
        // facades re-post it.
        journalService.deleteBySourceRef("payment:${paymentId}" as String)
        // ADVANCE payments post via "advance:${txId}" (one advance per tx, enforced above).
        if (payment.paymentMode == PaymentMode.ADVANCE) {
            advanceService.deleteAdvanceApplicationJournal(transactionId)
        }

        // Explicit delete first, then remove from collection so orphanRemoval is consistent
        paymentHistoryRepository.deleteById(paymentId)
        paymentHistoryRepository.flush()
        transaction.paymentHistory.removeIf { it.id == paymentId }
        transaction.updatePaymentState()
        transactionRepository.save(transaction)
        // Use pessimistic lock when recalculating party balance
        def lockedParty = partyRepository.findByIdForUpdate(party.id)
            .orElseThrow { new InvalidTransactionException("Party not found") }
        def transactions = transactionRepository.findByPartyId(lockedParty.id)
        balanceCalculator.recalculatePartyBalance(lockedParty, transactions)
        partyRepository.save(lockedParty)

        return Optional.ofNullable(reversal)
    }

    /**
     * Clear all payments from a transaction.
     * Collects advance-reversal info and removes all payment records, recalculates balances.
     * Advance reversals delegated to caller to break AdvanceService ↔ PaymentService cycle.
     * All operations are atomic.
     */
    @Transactional
    PaymentClearResult clearAllPayments(Long transactionId) {
        def transaction = transactionRepository.findById(transactionId)
            .orElseThrow { new InvalidTransactionException("Transaction not found") }

        if (transaction.closedAt != null)
            throw new InvalidTransactionException("Cannot clear payments from closed transaction. Financial year has been locked.")

        def party = partyRepository.findById(transaction.party.id)
            .orElseThrow { new InvalidTransactionException("Party not found") }

        // Force-load payment history, collect reversal info instead of calling advanceService
        def payments = paymentHistoryRepository.findByTransactionId(transactionId)
        def reversals = payments.findAll { it.paymentMode == PaymentMode.ADVANCE }.collect { p ->
            new AdvanceReversal(party, transaction.type, p.amount)
        }

        // Clean journal entries for each payment first so none dangle after bulk delete.
        payments.each { p -> journalService.deleteBySourceRef("payment:${p.id}" as String) }
        // If any ADVANCE payments were in the batch, drop the matching advance journal.
        if (payments.any { it.paymentMode == PaymentMode.ADVANCE }) {
            advanceService.deleteAdvanceApplicationJournal(transactionId)
        }

        paymentHistoryRepository.deleteAll(payments)
        paymentHistoryRepository.flush()
        transaction.paymentHistory.clear()
        transaction.updatePaymentState()  // recalculates paidAmount=0, dueAmount=amount from empty history

        def saved = transactionRepository.save(transaction)
        // Use pessimistic lock when recalculating party balance
        def lockedParty = partyRepository.findByIdForUpdate(party.id)
            .orElseThrow { new InvalidTransactionException("Party not found") }
        def transactions = transactionRepository.findByPartyId(lockedParty.id)
        balanceCalculator.recalculatePartyBalance(lockedParty, transactions)
        partyRepository.save(lockedParty)

        return new PaymentClearResult(saved, reversals)
    }

    static class PaymentClearResult {
        final Transaction transaction
        final List<AdvanceReversal> reversals

        PaymentClearResult(Transaction transaction, List<AdvanceReversal> reversals) {
            this.transaction = transaction
            this.reversals = reversals
        }
    }

    /**
     * Low-level helper to append a PaymentHistory row onto a transaction's collection.
     * No flushing, no balance recalculation — caller controls the surrounding flow.
     */
    void addPaymentRecord(Transaction transaction, BigDecimal amount,
                          LocalDate date, String mode, String ref, String remarks,
                          Account account = null) {
        transaction.paymentHistory.add(new PaymentHistory(
            transaction    : transaction,
            amount         : amount,
            paymentDate    : date,
            paymentMode    : PaymentMode.valueOf(mode),
            referenceNumber: ref,
            remarks        : remarks,
            account        : account
        ))
    }
}
