package com.trading.app.event.listener

import com.trading.app.event.TransactionCreatedEvent
import com.trading.app.event.PaymentAppliedEvent
import com.trading.app.event.TransactionReversedEvent
import com.trading.app.security.TenantContext
import com.trading.app.service.PartyBalanceService
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component

/**
 * Balance Update Listener: Audit/logging only (non-critical side effect).
 *
 * IMPORTANT: Balance updates for critical transactions are done in TransactionService
 * within @Transactional boundary. This listener is purely for logging.
 *
 * If this listener fails, the transaction has already committed (balance already updated).
 * This listener is just a bonus audit trail.
 */
@Component
class BalanceUpdateListener {
    private static final Logger log = LoggerFactory.getLogger(BalanceUpdateListener)

    @Autowired PartyBalanceService partyBalanceService

    @EventListener
    void onTransactionCreated(TransactionCreatedEvent event) {
        TenantContext.setUserId(event.tenantId)
        try {
            log.info("Transaction created: id={}, party={}, amount={}",
                event.transaction.id, event.transaction.party.name, event.transaction.amount)
        } finally {
            TenantContext.clear()
        }
    }

    @EventListener
    void onPaymentApplied(PaymentAppliedEvent event) {
        TenantContext.setUserId(event.tenantId)
        try {
            log.info("Payment applied: transactionId={}, amount={}, partyId={}",
                event.transactionId, event.amount, event.partyId)
        } finally {
            TenantContext.clear()
        }
    }

    @EventListener
    void onTransactionReversed(TransactionReversedEvent event) {
        TenantContext.setUserId(event.tenantId)
        try {
            log.info("Transaction reversed: id={}, party={}",
                event.transaction.id, event.transaction.party.name)
        } finally {
            TenantContext.clear()
        }
    }
}
