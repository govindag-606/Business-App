package com.trading.app.service

import com.trading.app.entity.PaymentHistory
import com.trading.app.entity.CashPayment
import com.trading.app.entity.ReconciliationStatus
import com.trading.app.repository.PaymentHistoryRepository
import com.trading.app.repository.CashPaymentRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.Date

@Service
class AccountReconciliationService {

    private final PaymentHistoryRepository paymentHistoryRepository
    private final CashPaymentRepository cashPaymentRepository

    AccountReconciliationService(PaymentHistoryRepository paymentHistoryRepository,
                                CashPaymentRepository cashPaymentRepository) {
        this.paymentHistoryRepository = paymentHistoryRepository
        this.cashPaymentRepository = cashPaymentRepository
    }

    /**
     * Mark a PaymentHistory entry as reconciled (matched to bank statement).
     * Sets reconciliation status to MATCHED and records the reconciliation date.
     */
    @Transactional
    PaymentHistory reconcilePayment(Long paymentHistoryId) {
        def payment = paymentHistoryRepository.findById(paymentHistoryId)
            .orElseThrow { new IllegalArgumentException("Payment not found: $paymentHistoryId") }

        payment.reconciliationStatus = ReconciliationStatus.MATCHED
        payment.reconciliationDate = new Date()
        return paymentHistoryRepository.save(payment)
    }

    /**
     * Mark a CashPayment entry as reconciled.
     * Sets reconciliation status to MATCHED and records the reconciliation date.
     */
    @Transactional
    CashPayment reconcileCashPayment(Long cashPaymentId) {
        def payment = cashPaymentRepository.findById(cashPaymentId)
            .orElseThrow { new IllegalArgumentException("Cash payment not found: $cashPaymentId") }

        payment.reconciliationStatus = ReconciliationStatus.MATCHED
        payment.reconciliationDate = new Date()
        return cashPaymentRepository.save(payment)
    }

    /**
     * Mark payment as unmatched (bank statement shows different amount or timing issue).
     * Helps identify discrepancies for investigation.
     */
    @Transactional
    PaymentHistory markPaymentUnmatched(Long paymentHistoryId) {
        def payment = paymentHistoryRepository.findById(paymentHistoryId)
            .orElseThrow { new IllegalArgumentException("Payment not found: $paymentHistoryId") }

        payment.reconciliationStatus = ReconciliationStatus.UNMATCHED
        payment.reconciliationDate = new Date()
        return paymentHistoryRepository.save(payment)
    }

    /**
     * Get unreconciled payments for an account (for bank statement matching).
     * Returns all PENDING and UNMATCHED payments ordered by date.
     */
    List<PaymentHistory> getUnreconciledPayments(Long accountId) {
        def pending = paymentHistoryRepository.findByAccountIdAndReconciliationStatus(
            accountId, ReconciliationStatus.PENDING
        )
        def unmatched = paymentHistoryRepository.findByAccountIdAndReconciliationStatus(
            accountId, ReconciliationStatus.UNMATCHED
        )
        (pending + unmatched).sort { it.paymentDate }
    }

    /**
     * Get reconciliation summary for account: counts by status, total reconciled amount.
     */
    Map<String, Object> getReconciliationSummary(Long accountId) {
        def allPayments = paymentHistoryRepository.findByAccountId(accountId)
        def byStatus = allPayments.groupBy { it.reconciliationStatus }

        def matched = byStatus[ReconciliationStatus.MATCHED] ?: []
        def pending = byStatus[ReconciliationStatus.PENDING] ?: []
        def unmatched = byStatus[ReconciliationStatus.UNMATCHED] ?: []

        return [
            pendingCount: pending.size(),
            matchedCount: matched.size(),
            unmatchedCount: unmatched.size(),
            totalAmount: allPayments.sum { it.amount } ?: 0.0,
            matchedAmount: matched.sum { it.amount } ?: 0.0,
            pendingAmount: pending.sum { it.amount } ?: 0.0,
            unmatchedAmount: unmatched.sum { it.amount } ?: 0.0
        ]
    }
}
