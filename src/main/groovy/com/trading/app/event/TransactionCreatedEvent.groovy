package com.trading.app.event

import com.trading.app.entity.Transaction
import org.springframework.context.ApplicationEvent

class TransactionCreatedEvent extends ApplicationEvent {
    Transaction transaction
    Long tenantId

    TransactionCreatedEvent(Object source, Transaction transaction, Long tenantId) {
        super(source)
        this.transaction = transaction
        this.tenantId = tenantId
    }
}
