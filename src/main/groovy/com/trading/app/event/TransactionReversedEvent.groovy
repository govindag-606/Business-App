package com.trading.app.event

import com.trading.app.entity.Transaction
import org.springframework.context.ApplicationEvent

class TransactionReversedEvent extends ApplicationEvent {
    Transaction transaction
    Long tenantId

    TransactionReversedEvent(Object source, Transaction transaction, Long tenantId) {
        super(source)
        this.transaction = transaction
        this.tenantId = tenantId
    }
}
