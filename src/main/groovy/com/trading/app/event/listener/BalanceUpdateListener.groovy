package com.trading.app.event.listener

import com.trading.app.event.TransactionCreatedEvent
import com.trading.app.event.PaymentAppliedEvent
import com.trading.app.event.TransactionReversedEvent
import com.trading.app.security.TenantContext
import com.trading.app.service.PartyBalanceService
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component

@Component
class BalanceUpdateListener {

    @Autowired PartyBalanceService partyBalanceService

    @EventListener
    void onTransactionCreated(TransactionCreatedEvent event) {
        TenantContext.setUserId(event.tenantId)
        try {
            partyBalanceService.recalculateBalance(event.transaction.party.id)
        } finally {
            TenantContext.clear()
        }
    }

    @EventListener
    void onPaymentApplied(PaymentAppliedEvent event) {
        TenantContext.setUserId(event.tenantId)
        try {
            partyBalanceService.recalculateBalance(event.partyId)
        } finally {
            TenantContext.clear()
        }
    }

    @EventListener
    void onTransactionReversed(TransactionReversedEvent event) {
        TenantContext.setUserId(event.tenantId)
        try {
            partyBalanceService.recalculateBalance(event.transaction.party.id)
        } finally {
            TenantContext.clear()
        }
    }
}
