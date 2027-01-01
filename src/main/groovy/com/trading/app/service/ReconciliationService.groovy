package com.trading.app.service
import groovy.transform.PackageScope
import com.trading.app.exception.ValidationException

import com.trading.app.entity.*
import com.trading.app.entity.account.*
import com.trading.app.entity.party.*
import com.trading.app.entity.ledger.*
import com.trading.app.repository.*
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * Reconciliation service: match transactions against bank statements.
 * Auto-match on amount + date proximity (3-day window).
 */
@Service
class ReconciliationService {

    @PackageScope final TransactionReconciliationRepository reconciliationRepository
    @PackageScope final TransactionRepository transactionRepository
    @PackageScope final PaymentHistoryRepository paymentHistoryRepository

    ReconciliationService(TransactionReconciliationRepository reconciliationRepository, TransactionRepository transactionRepository, PaymentHistoryRepository paymentHistoryRepository) {
        this.reconciliationRepository = reconciliationRepository
        this.transactionRepository = transactionRepository
        this.paymentHistoryRepository = paymentHistoryRepository
    }

    private static final int DATE_MATCH_WINDOW_DAYS = 3

    @Transactional
    TransactionReconciliation createPendingReconciliation(Transaction transaction, BigDecimal bankAmount, LocalDate bankDate) {
        def reconciliation = new TransactionReconciliation(
            transaction: transaction,
            bankStatementAmount: bankAmount,
            bankStatementDate: bankDate,
            status: ReconciliationStatus.PENDING,
            createdBy: "SYSTEM",
            createdAt: LocalDateTime.now()
        )
        return reconciliationRepository.save(reconciliation)
    }

    @Transactional
    void autoMatchReconciliations() {
        def pending = reconciliationRepository.findByStatus(ReconciliationStatus.PENDING)
        pending.each { rec ->
            def result = tryAutoMatch(rec)
            if (result.matched) {
                rec.status = ReconciliationStatus.MATCHED
                rec.reconciliationDate = LocalDateTime.now()
                reconciliationRepository.save(rec)
            } else if (result.ambiguous) {
                rec.status = ReconciliationStatus.AMBIGUOUS
                rec.notes = "Multiple payments found (${result.count} matches). Manual selection required."
                rec.reconciliationDate = LocalDateTime.now()
                reconciliationRepository.save(rec)
            }
        }
    }

    @Transactional
    void manualMatch(Long reconciliationId, Long paymentHistoryId) {
        def reconciliation = reconciliationRepository.findById(reconciliationId)
            .orElseThrow { new ValidationException("Reconciliation not found: $reconciliationId") }
        def payment = paymentHistoryRepository.findById(paymentHistoryId)
            .orElseThrow { new ValidationException("Payment not found: $paymentHistoryId") }
        if (payment.transaction?.id != reconciliation.transaction?.id)
            throw new ValidationException("This payment belongs to another bill. Pick a payment of the bill on this statement line.")

        reconciliation.matchedPaymentHistory = payment
        reconciliation.status = ReconciliationStatus.MATCHED
        reconciliation.reconciliationDate = LocalDateTime.now()
        reconciliationRepository.save(reconciliation)
    }

    @Transactional
    void markUnmatched(Long reconciliationId, String reason) {
        def reconciliation = reconciliationRepository.findById(reconciliationId)
            .orElseThrow { new ValidationException("Reconciliation not found: $reconciliationId") }

        reconciliation.status = ReconciliationStatus.UNMATCHED
        reconciliation.notes = reason
        reconciliation.reconciliationDate = LocalDateTime.now()
        reconciliationRepository.save(reconciliation)
    }

    @Transactional
    void manualOverride(Long reconciliationId, String reason) {
        def reconciliation = reconciliationRepository.findById(reconciliationId)
            .orElseThrow { new ValidationException("Reconciliation not found: $reconciliationId") }

        reconciliation.status = ReconciliationStatus.MANUAL_OVERRIDE
        reconciliation.notes = reason
        reconciliation.reconciliationDate = LocalDateTime.now()
        reconciliationRepository.save(reconciliation)
    }

    List<TransactionReconciliation> getPendingReconciliations() {
        return reconciliationRepository.findByStatusOrderByCreatedAtDesc(ReconciliationStatus.PENDING)
    }

    List<TransactionReconciliation> getMatchedReconciliations() {
        return reconciliationRepository.findByStatusOrderByCreatedAtDesc(ReconciliationStatus.MATCHED)
    }

    List<TransactionReconciliation> getUnmatchedReconciliations() {
        return reconciliationRepository.findByStatusOrderByCreatedAtDesc(ReconciliationStatus.UNMATCHED)
    }

    List<TransactionReconciliation> getAmbiguousReconciliations() {
        return reconciliationRepository.findByStatusOrderByCreatedAtDesc(ReconciliationStatus.AMBIGUOUS)
    }

    /** Candidate ledger transactions for a bank-statement line (exact amount + date). */
    List<Transaction> findCandidateTransactions(BigDecimal amount, LocalDate date) {
        return transactionRepository.findByAmountAndDate(amount, date)
    }

    Map<String, Long> getReconciliationStats() {
        return [
            pending: reconciliationRepository.countByStatus(ReconciliationStatus.PENDING),
            matched: reconciliationRepository.countByStatus(ReconciliationStatus.MATCHED),
            unmatched: reconciliationRepository.countByStatus(ReconciliationStatus.UNMATCHED),
            overridden: reconciliationRepository.countByStatus(ReconciliationStatus.MANUAL_OVERRIDE)
        ]
    }

    // ─── PRIVATE ─────────────────────────────────────────────────

    /**
     * ponytail: Lazy matching — exact amount + date within 3 days window.
     * Returns [matched: boolean, ambiguous: boolean, count: int]
     * Upgrade to fuzzy matching (±rounding tolerance) if false negatives increase.
     */
    private Map<String, Object> tryAutoMatch(TransactionReconciliation rec) {
        def txn = rec.transaction
        def bankDate = rec.bankStatementDate
        def bankAmount = rec.bankStatementAmount

        // Find payments within date window matching exact amount
        def payments = txn.paymentHistory?.findAll { p ->
            (p.amount == bankAmount) &&
            (p.paymentDate >= bankDate.minusDays(DATE_MATCH_WINDOW_DAYS)) &&
            (p.paymentDate <= bankDate.plusDays(DATE_MATCH_WINDOW_DAYS))
        }

        if (payments?.size() == 1) {
            rec.matchedPaymentHistory = payments[0]
            return [matched: true, ambiguous: false, count: 0]
        }

        if (payments?.size() > 1) {
            // Multiple matches — ambiguous, need manual selection
            return [matched: false, ambiguous: true, count: payments.size()]
        }

        // No matching payment: stays PENDING, even if the invoice amount equals the bank amount.
        return [matched: false, ambiguous: false, count: 0]
    }

    @Transactional
    void markAmbiguous(Long reconciliationId, String reason) {
        def reconciliation = reconciliationRepository.findById(reconciliationId)
            .orElseThrow { new ValidationException("Reconciliation not found: $reconciliationId") }

        reconciliation.status = ReconciliationStatus.AMBIGUOUS
        reconciliation.notes = reason
        reconciliation.reconciliationDate = LocalDateTime.now()
        reconciliationRepository.save(reconciliation)
    }
}
