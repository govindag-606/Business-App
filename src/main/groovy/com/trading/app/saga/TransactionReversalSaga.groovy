package com.trading.app.saga

import com.trading.app.entity.Transaction
import com.trading.app.entity.TransactionStatus
import com.trading.app.exception.InvalidTransactionException
import com.trading.app.repository.TransactionRepository
import com.trading.app.service.PaymentService
import com.trading.app.service.PartyBalanceService
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

/**
 * Saga: Transaction Reversal Workflow
 *
 * Steps:
 * 1. Validate transaction is ACTIVE (not already reversed)
 * 2. Clear all payment history (soft-delete)
 * 3. Mark transaction as REVERSED
 * 4. Update dueAmount to original amount
 * 5. Recalculate party balance
 * 6. Trigger inventory reversal event
 * 7. If any step fails, transaction remains in ACTIVE state (no partial reversal)
 *
 * Ensures transaction reversal is atomic: all-or-nothing.
 */
@Component
class TransactionReversalSaga {
    private static final Logger log = LoggerFactory.getLogger(TransactionReversalSaga)

    @Autowired TransactionRepository transactionRepository
    @Autowired PaymentService paymentService
    @Autowired PartyBalanceService partyBalanceService

    @Transactional
    void reverseTransaction(Long transactionId) {
        log.info("Starting transaction reversal saga: txnId={}", transactionId)

        // Step 1: Load and validate
        def txn = transactionRepository.findById(transactionId)
            .orElseThrow { new InvalidTransactionException("Transaction not found: $transactionId") }

        if (txn.status != TransactionStatus.ACTIVE) {
            throw new InvalidTransactionException(
                "Cannot reverse transaction $transactionId. Status is ${txn.status}, expected ACTIVE")
        }

        try {
            // Step 2: Clear payment history (soft-delete)
            log.info("Clearing payments: txnId={}, paymentCount={}", transactionId, txn.paymentHistory.size())
            paymentService.clearAllPayments(transactionId)

            // Step 3: Mark transaction as REVERSED
            log.info("Marking transaction as REVERSED: txnId={}", transactionId)
            txn.status = TransactionStatus.REVERSED
            txn.dueAmount = txn.amount  // Restore to full amount

            // Step 4: Save reversed transaction
            transactionRepository.save(txn)

            // Step 5: Recalculate party balance
            log.info("Recalculating balance after reversal: partyId={}", txn.party.id)
            partyBalanceService.recalculateBalance(txn.party.id)

            // Note: Inventory reversal is handled by TransactionReversedEvent listener
            log.info("Transaction reversal saga completed: txnId={}", transactionId)
        } catch (Exception e) {
            // No compensating action needed: transaction remains ACTIVE on failure
            log.error("Transaction reversal saga failed: txnId={}, error={}", transactionId, e.message)
            throw e
        }
    }
}
