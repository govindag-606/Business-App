package com.trading.app.service
import groovy.transform.PackageScope

import com.trading.app.entity.Inventory
import com.trading.app.entity.Product
import com.trading.app.entity.account.Account
import com.trading.app.entity.ledger.TransactionType
import com.trading.app.entity.ledger.VoucherType
import com.trading.app.repository.AccountRepository
import com.trading.app.repository.InventoryRepository
import com.trading.app.repository.JournalEntryRepository
import com.trading.app.repository.TransactionRepository
import com.trading.app.util.FinancialYears
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Lazy
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate

@Service
class InventoryService {

    @PackageScope final InventoryRepository inventoryRepository
    @PackageScope final TransactionRepository transactionRepository
    @PackageScope final com.trading.app.repository.InvoiceLineItemRepository invoiceLineItemRepository
    @PackageScope final AccountRepository accountRepository
    @PackageScope final JournalService journalService
    @PackageScope final JournalEntryRepository journalEntryRepository
    // @Lazy: FinancialYearService sits higher in the service graph; avoids a constructor cycle.
    @Autowired @Lazy FinancialYearService financialYearService

    InventoryService(InventoryRepository inventoryRepository,
                     TransactionRepository transactionRepository,
                     com.trading.app.repository.InvoiceLineItemRepository invoiceLineItemRepository,
                     AccountRepository accountRepository,
                     JournalService journalService,
                     JournalEntryRepository journalEntryRepository) {
        this.inventoryRepository = inventoryRepository
        this.transactionRepository = transactionRepository
        this.invoiceLineItemRepository = invoiceLineItemRepository
        this.accountRepository = accountRepository
        this.journalService = journalService
        this.journalEntryRepository = journalEntryRepository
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
     * Posts a one-time opening-stock journal: Dr Inventory / Cr Capital A/c
     * (proprietor contributed stock to the business). Idempotent via sourceRef.
     * An edit of opening stock or rate re-posts the voucher (repostOpeningStockJournal).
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
        postOpeningStockJournal(product)
    }

    // Replace the opening-stock voucher after product.openingStock / openingStockRate changed.
    @Transactional
    void repostOpeningStockJournal(Product product) {
        def ref = "openingStock:${product.id}" as String
        if (inClosedYear(ref)) return
        // Keep the original voucher date so the value stays in its financial year.
        LocalDate date = journalEntryRepository.findBySourceRef(ref)[0]?.entryDate ?: LocalDate.now()
        journalService.deleteBySourceRef(ref)
        postOpeningStockJournal(product, date)
    }

    // A closed year's voucher is never rewritten (same rule as TransactionService.repostInvoiceVoucher).
    private boolean inClosedYear(String ref) {
        def entry = journalEntryRepository.findBySourceRef(ref)[0]
        entry != null && financialYearService.getClosedFinancialYears().contains(FinancialYears.labelOf(entry.entryDate))
    }

    private void postOpeningStockJournal(Product product, LocalDate date = LocalDate.now()) {
        BigDecimal qty  = product.openingStock ?: 0.0G
        BigDecimal rate = product.openingStockRate ?: 0.0G
        if (qty.signum() <= 0 || rate.signum() <= 0) return
        BigDecimal value = qty.multiply(rate).setScale(2, BigDecimal.ROUND_HALF_UP)
        if (value.signum() <= 0) return
        def ref = "openingStock:${product.id}" as String
        if (!journalEntryRepository.findBySourceRef(ref).isEmpty()) return
        Account inventory = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("Inventory")
        Account capital   = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("Capital A/c")
        if (inventory == null || capital == null) return   // chart not seeded yet; backfill catches it
        journalService.post(
            VoucherType.JOURNAL,
            date,
            "Opening stock: ${product.name} × ${qty}",
            [ journalService.debit (inventory, value),
              journalService.credit(capital,   value) ],
            null, ref, null
        )
    }

    @Transactional
    void deleteByProduct(Product product) {
        def inv = inventoryRepository.findByProduct(product)
        if (inv) inventoryRepository.deleteById(inv.id)
        // A deleted product must not leave its opening value in the Inventory ledger.
        def ref = "openingStock:${product.id}" as String
        if (!inClosedYear(ref)) journalService.deleteBySourceRef(ref)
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
            BigDecimal min = inv.product.minStockLevel
            [
                productName : inv.product.name,
                unit        : inv.product.unit,
                hsnCode     : inv.product.hsnCode,
                gstRate     : inv.product.gstRate,
                lowStock    : min != null && q < min,
                quantity    : q,
                averagePrice: avg.setScale(2, BigDecimal.ROUND_HALF_UP),
                stockValue  : (q * avg).setScale(2, BigDecimal.ROUND_HALF_UP),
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

    // On-hand quantity per product id, in one query. Products without an inventory row are absent.
    @Transactional(readOnly = true)
    Map<Long, BigDecimal> getQuantitiesByProductId(Collection<Long> productIds) {
        if (!productIds) return [:]
        inventoryRepository.findByProductIdIn(productIds).collectEntries { [it.product.id, it.quantity ?: 0.0G] }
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

    // Get Inventory record by Product (for COGS and balance calculations)
    Inventory getByProduct(Product product) {
        return product ? inventoryRepository.findByProduct(product) : null
    }
}
