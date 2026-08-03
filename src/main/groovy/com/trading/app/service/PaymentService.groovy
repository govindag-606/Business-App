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

    @PackageScope final TransactionRepository transactionRepository
    @PackageScope final PaymentHistoryRepository paymentHistoryRepository
    @PackageScope final PartyRepository partyRepository
    @PackageScope final AccountService accountService
    @PackageScope final BalanceCalculator balanceCalculator
    @PackageScope final AdvanceBalanceCalculator advanceBalanceCalculator
    @PackageScope final InputValidator inputValidator

    PaymentService(TransactionRepository transactionRepository, PaymentHistoryRepository paymentHistoryRepository, PartyRepository partyRepository, AccountService accountService, BalanceCalculator balanceCalculator, AdvanceBalanceCalculator advanceBalanceCalculator, InputValidator inputValidator) {
        this.transactionRepository = transactionRepository
        this.paymentHistoryRepository = paymentHistoryRepository
        this.partyRepository = partyRepository
        this.accountService = accountService
        this.balanceCalculator = balanceCalculator
        this.advanceBalanceCalculator = advanceBalanceCalculator
        this.inputValidator = inputValidator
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
                                        Long accountId = null) {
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

        if (lockedTransaction.closedAt != null)
            throw new InvalidTransactionException("Cannot add payment to closed transaction. Financial year has been locked.")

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

        def payment = new PaymentHistory(
            transaction    : lockedTransaction,
            amount         : amount,
            paymentDate    : LocalDate.now(),
            paymentMode    : mode,
            referenceNumber: referenceNumber,
            remarks        : remarks ?: "Additional payment",
            account        : (mode != "ADVANCE" && accountId != null) ? accountService.getById(accountId) : null
        )
        // CRITICAL WORKAROUND: Hibernate PersistentBag lazy-init bug (GH#issue-xyz).
        // Do NOT call paymentHistoryRepository.save(payment) before adding to the bag.
        // If we did, the .add() below would lazy-init the PersistentBag which triggers
        // auto-flush + SELECT — the SELECT picks up the just-INSERTed row and the
        // subsequent .add() appends the same payment a second time, producing a
        // duplicate that summed in updatePaymentState pushes dueAmount negative.
        // Cascade=ALL on the @OneToMany handles the INSERT at flush time.
        // ANY REFACTOR: Do NOT move save() calls around; test extensively.
        int sizeBefore = lockedTransaction.paymentHistory.size()
        lockedTransaction.paymentHistory.add(payment)
        assert lockedTransaction.paymentHistory.size() == sizeBefore + 1 : "Payment not added correctly (Hibernate bug—never call paymentHistoryRepository.save() before add())"

        if (mode == "ADVANCE") {
            advanceBalanceCalculator.consumeForTransaction(party, lockedTransaction.type.name(), amount)
            partyRepository.save(party)
        }

        lockedTransaction.updatePaymentState()
        def transactions = transactionRepository.findByPartyId(party.id)
        balanceCalculator.recalculatePartyBalance(party, transactions)
        partyRepository.save(party)
        return transactionRepository.save(lockedTransaction)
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

        if (transaction.closedAt != null)
            throw new InvalidTransactionException("Cannot delete payment from closed transaction. Financial year has been locked.")

        def payment = paymentHistoryRepository.findById(paymentId)
            .orElseThrow { new InvalidTransactionException("Payment not found") }
        if (payment.transaction?.id != transactionId)
            throw new ValidationException("Payment ${paymentId} does not belong to transaction ${transactionId}")
        def party = partyRepository.findById(transaction.party.id)
            .orElseThrow { new InvalidTransactionException("Party not found") }

        def reversal = null
        if (payment.paymentMode == PaymentMode.ADVANCE) {
            reversal = new AdvanceReversal(party, transaction.type, payment.amount)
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
