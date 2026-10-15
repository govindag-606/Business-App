package com.trading.app.service
import groovy.transform.PackageScope

import com.trading.app.entity.Inventory
import com.trading.app.entity.Product
import com.trading.app.entity.ledger.TransactionType
import com.trading.app.repository.InventoryRepository
import com.trading.app.repository.TransactionRepository
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate

@Service
class InventoryService {

    @PackageScope final InventoryRepository inventoryRepository
    @PackageScope final TransactionRepository transactionRepository
    @PackageScope final com.trading.app.repository.InvoiceLineItemRepository invoiceLineItemRepository

    InventoryService(InventoryRepository inventoryRepository,
                     TransactionRepository transactionRepository,
                     com.trading.app.repository.InvoiceLineItemRepository invoiceLineItemRepository) {
        this.inventoryRepository = inventoryRepository
        this.transactionRepository = transactionRepository
        this.invoiceLineItemRepository = invoiceLineItemRepository
    }

    /**
     * Recalculate inventory quantity and average price from all transactions and opening stock.
     * Reads all relevant transactions and atomically updates inventory record.
     * Safe to call with product=null for CASH_ONLY transactions.
     */
    @Transactional
    void recalculate(Product product) {
        if (product == null) return

        def purchaseTxns = transactionRepository.findByProductIdAndType(product.id, TransactionType.PURCHASE)
        def saleTxns     = transactionRepository.findByProductIdAndType(product.id, TransactionType.SALE)

        BigDecimal openingQty   = product.openingStock     ?: 0.0
        BigDecimal openingValue = (openingQty * (product.openingStockRate ?: 0.0)).setScale(2, BigDecimal.ROUND_HALF_UP)
        BigDecimal purchaseQty  = 0.0G
        BigDecimal soldQty      = 0.0G
        BigDecimal purchaseValue = 0.0G

        // Sum quantities from single-line mode (old product field)
        purchaseQty += purchaseTxns.sum { it.quantity ?: 0.0G } ?: 0.0G
        soldQty += saleTxns.sum { it.quantity ?: 0.0G } ?: 0.0G
        purchaseValue += purchaseTxns.sum { (it.quantity ?: 0.0G) * (it.rate ?: 0.0G) } ?: 0.0G

        // Multi-line mode: targeted query by (product, parent type) instead of walking all transactions.
        // Short-circuit entirely when no line items exist anywhere (single-line is the primary mode today).
        if (invoiceLineItemRepository.count() > 0L) {
            def purchaseLines = invoiceLineItemRepository.findByProductIdAndTransactionType(product.id, TransactionType.PURCHASE)
            def saleLines     = invoiceLineItemRepository.findByProductIdAndTransactionType(product.id, TransactionType.SALE)
            purchaseQty    += purchaseLines.sum { it.quantity ?: 0.0G } ?: 0.0G
            purchaseValue  += purchaseLines.sum { (it.quantity ?: 0.0G) * (it.rate ?: 0.0G) } ?: 0.0G
            soldQty        += saleLines.sum { it.quantity ?: 0.0G } ?: 0.0G
        }

        BigDecimal netQty        = [openingQty + purchaseQty - soldQty, 0.0G].max()
        BigDecimal totalForAvg   = openingQty + purchaseQty
        // ponytail: zero stock → zero avg; nothing on hand means no cost basis to display
        BigDecimal avgPrice      = (netQty > 0 && totalForAvg > 0) ? (openingValue + purchaseValue).divide(totalForAvg, 2, BigDecimal.ROUND_HALF_UP) : 0.0G

        def inventory = inventoryRepository.findByProduct(product) ?: new Inventory(product: product)
        inventory.quantity    = netQty
        inventory.averagePrice = avgPrice
        inventory.lastUpdated = new Date()
        inventoryRepository.save(inventory)
    }

    /**
     * Initialize inventory when a product is created with opening stock.
     */
    @Transactional
    void initialize(Product product) {
        if (product == null) return
        if ((product.openingStock ?: 0.0) <= 0) return
        def inventory = inventoryRepository.findByProduct(product) ?: new Inventory(product: product)
        inventory.quantity     = product.openingStock
        inventory.averagePrice = product.openingStockRate ?: 0.0
        inventory.lastUpdated  = new Date()
        inventoryRepository.save(inventory)
    }

    @Transactional
    void deleteByProduct(Product product) {
        def inv = inventoryRepository.findByProduct(product)
        if (inv) inventoryRepository.deleteById(inv.id)
    }

    BigDecimal getQuantity(Product product) {
        if (product == null) return 0.0
        inventoryRepository.findByProduct(product)?.quantity ?: 0.0
    }

    BigDecimal getAveragePrice(Product product) {
        if (product == null) return 0.0
        inventoryRepository.findByProduct(product)?.averagePrice ?: 0.0
    }

    // Max quantity available for a brand-new sale.
    BigDecimal availableForNewSale(Product product) {
        getQuantity(product)
    }

    // Max quantity available when editing an existing sale (excluding the transaction being edited).
    BigDecimal availableForEditSale(Product product, Long excludeTransactionId) {
        if (product == null) return 0.0
        def purchases  = transactionRepository.findByProductIdAndType(product.id, TransactionType.PURCHASE)
        def allSales   = transactionRepository.findByProductIdAndType(product.id, TransactionType.SALE)

        BigDecimal openingQty      = product.openingStock ?: 0.0
        BigDecimal totalPurchases  = purchases.sum { it.quantity } ?: 0.0
        BigDecimal otherSales      = allSales.findAll { it.id != excludeTransactionId }.sum { it.quantity } ?: 0.0

        return [openingQty + totalPurchases - otherSales, 0.0].max()
    }

    @Transactional(readOnly = true)
    Map getProductWiseSummary() {
        def items = inventoryRepository.findAll()
        def summary = items.collect { inv ->
            BigDecimal q = inv.quantity ?: 0.0G
            // ponytail: zero stock → zero avg at display time, so stale rows (last written before the recalculate fix) render correctly without re-triggering recalculate()
            BigDecimal avg = q > 0 ? (inv.averagePrice ?: 0.0G) : 0.0G
            [
                productName : inv.product.name,
                unit        : inv.product.unit,
                quantity    : q,
                averagePrice: avg,
                stockValue  : q * avg,
                lastUpdated : inv.lastUpdated
            ]
        }.sort { it.productName?.toLowerCase() }
        return [
            stockSummary   : summary,
            totalValue     : summary.sum { it.stockValue } ?: 0.0G,
            totalProducts  : summary.size(),
            productsInStock: summary.count { it.quantity > 0 }
        ]
    }

    // Stock info map for the API endpoint used by the edit-transaction form.
    Map stockInfoForEdit(Long transactionId, Product product) {
        if (product == null) return [:]
        def transaction = transactionRepository.findById(transactionId).orElse(null)
        BigDecimal available = availableForEditSale(product, transactionId)

        return [
            quantity              : getQuantity(product),
            unit                  : product.unit,
            productName           : product.name,
            availableForEdit      : available,
            existingTransactionQty: transaction?.quantity ?: 0.0,
            maxAllowedQuantity    : available,
            canEdit               : available > 0
        ]
    }
}
