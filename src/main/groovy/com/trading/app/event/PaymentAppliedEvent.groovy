package com.trading.app.event

import com.trading.app.entity.PaymentHistory
import org.springframework.context.ApplicationEvent
import java.math.BigDecimal

class PaymentAppliedEvent extends ApplicationEvent {
    PaymentHistory payment
    Long transactionId
    Long partyId
    BigDecimal amount
    Long tenantId

    PaymentAppliedEvent(Object source, PaymentHistory payment, Long transactionId, Long partyId, BigDecimal amount, Long tenantId) {
        super(source)
        this.payment = payment
        this.transactionId = transactionId
        this.partyId = partyId
        this.amount = amount
        this.tenantId = tenantId
    }
}
