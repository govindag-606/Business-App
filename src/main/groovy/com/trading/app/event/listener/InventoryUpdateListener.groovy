package com.trading.app.event.listener

import com.trading.app.event.TransactionCreatedEvent
import com.trading.app.event.TransactionReversedEvent
import com.trading.app.entity.TransactionType
import com.trading.app.security.TenantContext
import com.trading.app.service.InventoryService
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component

@Component
class InventoryUpdateListener {

    @Autowired InventoryService inventoryService

    @EventListener
    void onTransactionCreated(TransactionCreatedEvent event) {
        TenantContext.setUserId(event.tenantId)
        try {
            def txn = event.transaction
            if (txn.type == TransactionType.PURCHASE) {
                inventoryService.removeStock(txn.product.id, txn.quantity)
            } else if (txn.type == TransactionType.SALE) {
                inventoryService.addStock(txn.product.id, txn.quantity)
            }
        } finally {
            TenantContext.clear()
        }
    }

    @EventListener
    void onTransactionReversed(TransactionReversedEvent event) {
        TenantContext.setUserId(event.tenantId)
        try {
            def txn = event.transaction
            // Reverse inventory: PURCHASE reversal = add back, SALE reversal = remove
            if (txn.type == TransactionType.PURCHASE) {
                inventoryService.addStock(txn.product.id, txn.quantity)
            } else if (txn.type == TransactionType.SALE) {
                inventoryService.removeStock(txn.product.id, txn.quantity)
            }
        } finally {
            TenantContext.clear()
        }
    }
}
