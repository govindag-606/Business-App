package com.trading.app.event.listener

import com.trading.app.event.TransactionCreatedEvent
import com.trading.app.event.TransactionReversedEvent
import com.trading.app.security.TenantContext
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component

/**
 * Inventory Update Listener: Audit/logging only (non-critical side effect).
 *
 * IMPORTANT: Inventory updates for critical transactions are done in TransactionService
 * within @Transactional boundary. This listener is purely for logging.
 *
 * If this listener fails, the transaction has already committed (inventory already updated).
 * This listener is just a bonus audit trail.
 */
@Component
class InventoryUpdateListener {
    private static final Logger log = LoggerFactory.getLogger(InventoryUpdateListener)

    @EventListener
    void onTransactionCreated(TransactionCreatedEvent event) {
        TenantContext.setUserId(event.tenantId)
        try {
            def txn = event.transaction
            log.info("Inventory updated: productId={}, qty={}, type={}",
                txn.product.id, txn.quantity, txn.type)
        } finally {
            TenantContext.clear()
        }
    }

    @EventListener
    void onTransactionReversed(TransactionReversedEvent event) {
        TenantContext.setUserId(event.tenantId)
        try {
            def txn = event.transaction
            log.info("Inventory reversed: productId={}, qty={}, type={}",
                txn.product.id, txn.quantity, txn.type)
        } finally {
            TenantContext.clear()
        }
    }
}
