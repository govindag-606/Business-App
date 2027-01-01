package com.trading.app.service
import groovy.transform.PackageScope

import com.trading.app.entity.Inventory
import com.trading.app.entity.Product
import com.trading.app.entity.account.Account
import com.trading.app.entity.ledger.TransactionType
import com.trading.app.entity.ledger.JournalEntry
import com.trading.app.entity.ledger.VoucherType
import com.trading.app.exception.ValidationException
import com.trading.app.repository.AccountRepository
import com.trading.app.repository.InventoryRepository
import com.trading.app.repository.JournalEntryRepository
import com.trading.app.repository.JournalLineRepository
import com.trading.app.repository.TransactionRepository
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Lazy
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.RoundingMode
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
    @Autowired JournalLineRepository journalLineRepository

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
     * Rebuild a product's stock from its bills: quantity, value, and the cost of every sale.
     *
     * Moving weighted average: bills are walked by date (same day: in the order they were entered) and each sale
     * takes out quantity × (value on hand / quantity on hand). Whatever is left is exactly what the Inventory ledger
     * holds, so the Stock page and the balance sheet cannot drift apart, and correcting a purchase also corrects the
     * cost of the sales made after it. Sales of a closed year keep the cost they were closed with.
     *
     * @param closedBefore closedYearCosts taken before the change, where a change can reach into a closed year
     * @throws ValidationException if more would be sold than was ever bought, whichever screen caused it
     */
    @Transactional
    void recalculate(Product product, Map<String, BigDecimal> closedBefore = [:]) {
        if (product == null) return
        // Locked before the bills are read, so a second save of this product waits and then sees the first one's bills.
        def inventory = inventoryRepository.findByProductForUpdate(product).orElse(null) ?: new Inventory(product: product)
        Map stock = walk(product)
        if (stock.waiting) {
            BigDecimal sold = stock.moves.findAll { !it.incoming }.sum { it.quantity }
            BigDecimal had  = (product.openingStock ?: 0.0G) + (stock.moves.findAll { it.incoming }.sum { it.quantity } ?: 0.0G)
            throw new ValidationException(
                "Not enough stock of '${product.name}': ${sold} ${product.unit ?: ''} already sold, but only ${had} would have come in. ".replace('  ', ' ') +
                "Correct the sales first.")
        }
        if (closedBefore.any { String ref, BigDecimal cost -> stock.closedCosts[ref]?.compareTo(cost) != 0 })
            throw new ValidationException(
                "This would change the cost of '${product.name}' sold in a closed financial year. " +
                "Give a new bill a later date; to correct an old one, enter the difference in the current year.")
        postCosts(stock.moves.findAll { it.ref && !it.closed }, stock.posted)

        inventory.quantity     = stock.quantity
        inventory.stockValue   = money(stock.value)
        inventory.averagePrice = stock.quantity > 0 ? stock.value.divide(stock.quantity, 2, RoundingMode.HALF_UP) : 0.0G
        inventory.lastUpdated  = new Date()
        inventoryRepository.save(inventory)
    }

    /**
     * Cost of each sale of a closed year, worked out from the bills as they stand. Take it before a change and hand it to
     * recalculate: a different answer means the change reaches into the closed year, and it is refused.
     */
    Map<String, BigDecimal> closedYearCosts(Product product) {
        if (product?.id == null || financialYearService.getClosedFinancialYears().isEmpty()) return [:]
        return walk(product).closedCosts
    }

    private Map walk(Product product) {
        List<Map> moves = movementsOf(product)
        BigDecimal quantity = product.openingStock ?: 0.0G
        BigDecimal value    = money(quantity * (product.openingStockRate ?: 0.0G))
        List<String> closedYears = financialYearService.getClosedFinancialYears()
        Map<String, List> posted = postedCosts(moves.findAll { it.ref }*.ref)
        Map<String, BigDecimal> closedCosts = [:]

        // A sale dated before its stock arrived waits, and is costed when enough has come in.
        List<Map> waiting = []
        Closure takeOut = { Map sale ->
            BigDecimal cost = (value * sale.quantity).divide(quantity, 20, RoundingMode.HALF_UP)
            sale.closed = sale.ref != null && closedYears.contains(sale.year)
            if (sale.closed) {
                closedCosts[sale.ref as String] = money(cost)
                cost = posted[sale.ref]?.get(1) ?: 0.0G
            }
            quantity -= sale.quantity
            BigDecimal left = quantity.signum() == 0 && !sale.closed && value.signum() > 0 ? 0.0G : value - cost
            // Only the posted cost is in paise; the value keeps its fractions, so one sale of 10 costs the same as two of 5.
            sale.cost = money(value) - money(left)
            value     = left
        }
        moves.each { Map m ->
            if (m.incoming) {
                quantity += m.quantity
                value    += m.value
                waiting = waiting.findAll { Map sale -> if (sale.quantity > quantity) return true; takeOut(sale); return false }
            } else if (m.quantity > quantity) waiting << m
            else takeOut(m)
        }
        return [moves: moves, quantity: quantity, value: value, waiting: waiting, posted: posted, closedCosts: closedCosts]
    }

    private static BigDecimal money(BigDecimal amount) { amount.setScale(2, RoundingMode.HALF_UP) }

    // Every purchase and sale of the product, oldest first. ref = its cost voucher (bills only; no screen creates line items).
    private List<Map> movementsOf(Product product) {
        Closure move = { Long id, def date, TransactionType type, BigDecimal quantity, BigDecimal rate, BigDecimal discount, String number, String year, String ref ->
            boolean incoming = type == TransactionType.PURCHASE
            [id: id, date: date.toLocalDate(), incoming: incoming, quantity: quantity ?: 0.0G, value: incoming ? stockCost(quantity, rate, discount) : 0.0G,
             number: number, year: year, ref: incoming ? null : ref]
        }
        List<Map> moves = transactionRepository.findStockMoves(product.id).collect { Object[] r ->
            move(r[0], r[1], r[2], r[3], r[4], r[5], r[6], r[7], "cogs:${r[0]}" as String)
        }
        if (invoiceLineItemRepository.count() > 0L) TransactionType.values().each { type ->
            invoiceLineItemRepository.findByProductIdAndTransactionType(product.id, type).each {
                moves << move(it.transaction.id, it.transaction.transactionDate, type, it.quantity, it.rate, it.discountAmount, null, null, null)
            }
        }
        return moves.sort { a, b -> a.date <=> b.date ?: a.id <=> b.id }
    }

    /** cost voucher reference → [date, amount] as posted now. */
    private Map<String, List> postedCosts(List<String> refs) {
        Map<String, List> posted = [:]
        refs.collate(1000).each { part -> journalLineRepository.sumDebitsBySourceRef(part).each { Object[] r -> posted[r[0] as String] = [r[1], r[2]] } }
        return posted
    }

    //   Dr Cost of Goods Sold (EXPENSE) / Cr Inventory (ASSET); only vouchers whose amount or date changed are touched.
    private void postCosts(List<Map> sales, Map<String, List> posted) {
        def changed = sales.findAll { Map s ->
            def now = posted[s.ref]
            now == null ? s.cost > 0 : (now[0] != s.date || now[1].compareTo(s.cost) != 0)
        }
        if (changed.isEmpty()) return
        journalService.chartOfAccountsSeeder.ensureSeededForCurrentTenant()
        Account cogs      = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("Cost of Goods Sold")
        Account inventory = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("Inventory")
        Map<String, JournalEntry> vouchers = [:]
        changed.findAll { posted[it.ref] }*.ref.collate(1000).each { part -> journalEntryRepository.findWithLinesBySourceRefIn(part).each { vouchers[it.sourceRef] = it } }
        changed.each { Map s ->
            def voucher = vouchers[s.ref]
            if (s.cost <= 0) {
                if (voucher) journalEntryRepository.delete(voucher)
                return
            }
            String narration = "COGS for sale ${s.number ?: ('#' + s.id)} @ ₹${s.cost.divide(s.quantity, 2, RoundingMode.HALF_UP)}/unit"
            if (voucher) {
                voucher.entryDate = s.date
                voucher.narration = narration
                voucher.lines.each { if (it.debit > 0) it.debit = s.cost else it.credit = s.cost }
                journalEntryRepository.save(voucher)
            } else journalService.post(
                VoucherType.JOURNAL, s.date, narration,
                [ journalService.debit(cogs, s.cost), journalService.credit(inventory, s.cost) ],
                null, s.ref as String, s.year)
        }
    }

    // Net of discount, excluding GST: the same value the purchase voucher books into the Inventory ledger
    // (TransactionService.taxableValueForStock), so cost of goods sold takes out what was put in.
    private static BigDecimal stockCost(BigDecimal quantity, BigDecimal rate, BigDecimal discount) {
        money(((quantity ?: 0.0G) * (rate ?: 0.0G) - (discount ?: 0.0G)).max(0.0G))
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
        recalculate(product)
        postOpeningStockJournal(product)
    }

    // Replace the opening-stock voucher after product.openingStock / openingStockRate changed.
    @Transactional
    void repostOpeningStockJournal(Product product) {
        def ref = "openingStock:${product.id}" as String
        journalService.requireOpenYear(ref, "The opening stock of '${product.name}'")
        // Keep the original voucher date so the value stays in its financial year.
        LocalDate date = journalEntryRepository.findBySourceRef(ref)[0]?.entryDate ?: LocalDate.now()
        journalService.deleteBySourceRef(ref)
        postOpeningStockJournal(product, date)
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
        // A deleted product must not leave its opening value in the Inventory ledger.
        def ref = "openingStock:${product.id}" as String
        journalService.requireOpenYear(ref, "The opening stock of '${product.name}'")
        def inv = inventoryRepository.findByProduct(product)
        if (inv) inventoryRepository.deleteById(inv.id)
        journalService.deleteBySourceRef(ref)
    }

    BigDecimal getQuantity(Product product) {
        if (product == null) return 0.0
        inventoryRepository.findByProduct(product)?.quantity ?: 0.0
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
            BigDecimal avg = inv.averagePrice ?: 0.0G
            BigDecimal min = inv.product.minStockLevel
            [
                productName : inv.product.name,
                unit        : inv.product.unit,
                hsnCode     : inv.product.hsnCode,
                gstRate     : inv.product.gstRate,
                lowStock    : min != null && q < min,
                quantity    : q,
                averagePrice: avg.setScale(2, BigDecimal.ROUND_HALF_UP),
                stockValue  : inv.stockValue ?: money(q * avg),   // null only in a backup made before the column existed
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
}
