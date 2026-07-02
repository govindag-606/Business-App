package com.trading.app.event.listener

import com.trading.app.event.TransactionCreatedEvent
import com.trading.app.event.TransactionReversedEvent
import com.trading.app.entity.TransactionType
import com.trading.app.repository.InventoryRepository
import com.trading.app.security.TenantContext
import com.trading.app.service.DeadLetterService
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component

@Component
class InventoryUpdateListener {
    private static final Logger log = LoggerFactory.getLogger(InventoryUpdateListener)

    @Autowired InventoryRepository inventoryRepository
    @Autowired DeadLetterService deadLetterService

    @EventListener
    void onTransactionCreated(TransactionCreatedEvent event) {
        TenantContext.setUserId(event.tenantId)
        try {
            def txn = event.transaction
            updateInventory(txn.product.id, txn.quantity, txn.type, true)
            log.info("Inventory updated: productId={}, qty={}, type={}", txn.product.id, txn.quantity, txn.type)
        } catch (Exception e) {
            log.error("Inventory update failed: transactionId={}, error={}", event.transaction.id, e.message)
            deadLetterService.queue(event, "InventoryUpdateListener", e)
            // Don't rethrow; listener failure shouldn't block transaction
        } finally {
            TenantContext.clear()
        }
    }

    @EventListener
    void onTransactionReversed(TransactionReversedEvent event) {
        TenantContext.setUserId(event.tenantId)
        try {
            def txn = event.transaction
            updateInventory(txn.product.id, txn.quantity, txn.type, false)  // false = reversal
            log.info("Inventory reversed: productId={}, qty={}, type={}", txn.product.id, txn.quantity, txn.type)
        } catch (Exception e) {
            log.error("Inventory reversal failed: transactionId={}, error={}", event.transaction.id, e.message)
            deadLetterService.queue(event, "InventoryUpdateListener", e)
        } finally {
            TenantContext.clear()
        }
    }

    private void updateInventory(Long productId, BigDecimal quantity, TransactionType type, boolean isCreate) {
        // PESSIMISTIC LOCK: Prevent race conditions on inventory quantity
        def inventory = inventoryRepository.findByIdForUpdate(productId)
            .orElseThrow { new IllegalStateException("Inventory not found for product: $productId") }

        if (isCreate) {
            // Creating transaction
            if (type == TransactionType.PURCHASE) {
                inventory.quantity -= quantity  // We used stock
            } else if (type == TransactionType.SALE) {
                inventory.quantity += quantity  // We gained stock
            }
        } else {
            // Reversing transaction
            if (type == TransactionType.PURCHASE) {
                inventory.quantity += quantity  // Add back stock
            } else if (type == TransactionType.SALE) {
                inventory.quantity -= quantity  // Remove stock
            }
        }

        inventoryRepository.save(inventory)
    }
}
