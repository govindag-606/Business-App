package com.trading.app.event.listener

import com.trading.app.event.TransactionCreatedEvent
import com.trading.app.event.PaymentAppliedEvent
import com.trading.app.event.TransactionReversedEvent
import com.trading.app.security.TenantContext
import com.trading.app.service.PartyBalanceService
import com.trading.app.service.DeadLetterService
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component

@Component
class BalanceUpdateListener {
    private static final Logger log = LoggerFactory.getLogger(BalanceUpdateListener)

    @Autowired PartyBalanceService partyBalanceService
    @Autowired DeadLetterService deadLetterService

    @EventListener
    void onTransactionCreated(TransactionCreatedEvent event) {
        TenantContext.setUserId(event.tenantId)
        try {
            partyBalanceService.recalculateBalance(event.transaction.party.id)
            log.info("Balance updated: partyId={}", event.transaction.party.id)
        } catch (Exception e) {
            log.error("Balance update failed: transactionId={}, partyId={}, error={}",
                event.transaction.id, event.transaction.party.id, e.message)
            deadLetterService.queue(event, "BalanceUpdateListener", e)
        } finally {
            TenantContext.clear()
        }
    }

    @EventListener
    void onPaymentApplied(PaymentAppliedEvent event) {
        TenantContext.setUserId(event.tenantId)
        try {
            partyBalanceService.recalculateBalance(event.partyId)
            log.info("Balance updated after payment: partyId={}, amount={}", event.partyId, event.amount)
        } catch (Exception e) {
            log.error("Balance update failed after payment: partyId={}, amount={}, error={}",
                event.partyId, event.amount, e.message)
            deadLetterService.queue(event, "BalanceUpdateListener", e)
        } finally {
            TenantContext.clear()
        }
    }

    @EventListener
    void onTransactionReversed(TransactionReversedEvent event) {
        TenantContext.setUserId(event.tenantId)
        try {
            partyBalanceService.recalculateBalance(event.transaction.party.id)
            log.info("Balance recalculated after reversal: partyId={}", event.transaction.party.id)
        } catch (Exception e) {
            log.error("Balance update failed after reversal: transactionId={}, partyId={}, error={}",
                event.transaction.id, event.transaction.party.id, e.message)
            deadLetterService.queue(event, "BalanceUpdateListener", e)
        } finally {
            TenantContext.clear()
        }
    }
}
