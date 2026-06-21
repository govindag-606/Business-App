package com.trading.app.service

import com.trading.app.entity.PaymentHistory
import com.trading.app.entity.Transaction
import com.trading.app.entity.Party
import com.trading.app.repository.PaymentHistoryRepository
import com.trading.app.repository.TransactionRepository
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * Service for managing payment allocations to transactions.
 * Tracks which payments settle which invoices/transactions.
 * Allows flexible payment routing (e.g., one payment settling multiple invoices).
 */
@Service
class PaymentAllocationService {

    @Autowired PaymentHistoryRepository paymentHistoryRepository
    @Autowired TransactionRepository    transactionRepository

    /**
     * Allocate a payment to a specific target transaction.
     * Updates PaymentHistory.targetTransaction to track payment routing.
     * Allows one payment to settle multiple invoices if needed.
     *
     * @param paymentId ID of the PaymentHistory record to allocate
     * @param transactionId ID of the target transaction this payment settles
     * @return Updated PaymentHistory record
     * @throws RuntimeException if payment or transaction not found
     */
    @Transactional
    PaymentHistory allocatePaymentToTransaction(Long paymentId, Long transactionId) {
        def payment = paymentHistoryRepository.findById(paymentId)
            .orElseThrow { new RuntimeException("Payment not found: $paymentId") }

        def targetTxn = transactionRepository.findById(transactionId)
            .orElseThrow { new RuntimeException("Target transaction not found: $transactionId") }

        // Ensure payment and target transaction belong to same party
        if (payment.transaction?.party?.id != targetTxn.party?.id) {
            throw new RuntimeException(
                "Payment and target transaction must belong to the same party. " +
                "Payment party: ${payment.transaction?.party?.name}, " +
                "Target party: ${targetTxn.party?.name}"
            )
        }

        payment.targetTransaction = targetTxn
        return paymentHistoryRepository.save(payment)
    }

    /**
     * Deallocate a payment from its target transaction.
     * Clears targetTransaction to make payment unallocated.
     *
     * @param paymentId ID of the PaymentHistory record to deallocate
     * @return Updated PaymentHistory record
     * @throws RuntimeException if payment not found
     */
    @Transactional
    PaymentHistory deallocatePayment(Long paymentId) {
        def payment = paymentHistoryRepository.findById(paymentId)
            .orElseThrow { new RuntimeException("Payment not found: $paymentId") }

        payment.targetTransaction = null
        return paymentHistoryRepository.save(payment)
    }

    /**
     * Get all unallocated payments for a party.
     * Returns payments that don't have a targetTransaction assigned.
     *
     * @param partyId Party ID
     * @return List of unallocated PaymentHistory records
     */
    @Transactional(readOnly = true)
    List<PaymentHistory> getUnallocatedPayments(Long partyId) {
        def transactions = transactionRepository.findByPartyId(partyId)
        def payments = []

        transactions.each { txn ->
            txn.paymentHistory?.findAll { it.targetTransaction == null }.each { p ->
                payments << p
            }
        }

        return payments.sort { it.paymentDate }
    }

    /**
     * Get all payments allocated to a specific transaction.
     * Returns payments where targetTransaction matches the given transaction.
     *
     * @param transactionId Transaction ID
     * @return List of allocated PaymentHistory records
     */
    @Transactional(readOnly = true)
    List<PaymentHistory> getPaymentsAllocatedToTransaction(Long transactionId) {
        def txn = transactionRepository.findById(transactionId)
            .orElseThrow { new RuntimeException("Transaction not found: $transactionId") }

        txn.paymentHistory?.findAll { it.targetTransaction?.id == transactionId } ?: []
    }

    /**
     * Get payment allocation summary for a transaction.
     * Shows how this transaction's payments are allocated.
     *
     * @param transactionId Transaction ID
     * @return Map with transaction, total paid, allocated amounts, and unallocated
     */
    @Transactional(readOnly = true)
    Map getTransactionAllocationSummary(Long transactionId) {
        def txn = transactionRepository.findById(transactionId)
            .orElseThrow { new RuntimeException("Transaction not found: $transactionId") }

        BigDecimal totalPaid = txn.paidAmount ?: 0.0
        BigDecimal allocatedAmount = txn.paymentHistory
            ?.findAll { it.targetTransaction != null }
            ?.sum { it.amount } ?: 0.0
        BigDecimal unallocatedAmount = totalPaid - allocatedAmount

        return [
            transaction: txn,
            totalPaid: totalPaid,
            allocatedAmount: allocatedAmount,
            unallocatedAmount: unallocatedAmount,
            allocations: txn.paymentHistory?.findAll { it.targetTransaction != null } ?: []
        ]
    }

    /**
     * Get payment allocation summary for a party.
     * Shows allocation status across all party transactions.
     *
     * @param partyId Party ID
     * @return Map with party, total paid, allocated, and unallocated amounts
     */
    @Transactional(readOnly = true)
    Map getPartyAllocationSummary(Long partyId) {
        def transactions = transactionRepository.findByPartyId(partyId)

        BigDecimal totalPaid = transactions.sum { it.paidAmount ?: 0.0 } ?: 0.0
        BigDecimal allocatedAmount = 0.0
        BigDecimal unallocatedAmount = 0.0

        transactions.each { txn ->
            txn.paymentHistory?.each { p ->
                if (p.targetTransaction != null) {
                    allocatedAmount += p.amount
                } else {
                    unallocatedAmount += p.amount
                }
            }
        }

        return [
            partyId: partyId,
            totalPaid: totalPaid,
            allocatedAmount: allocatedAmount,
            unallocatedAmount: unallocatedAmount,
            unallocatedPayments: getUnallocatedPayments(partyId),
            percentAllocated: totalPaid > 0 ?
                ((allocatedAmount / totalPaid) * 100).setScale(1, BigDecimal.ROUND_HALF_UP) : 0
        ]
    }
}
