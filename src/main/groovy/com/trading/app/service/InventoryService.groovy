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
import com.trading.app.repository.CreditDebitNoteRepository
import com.trading.app.repository.InventoryRepository
import com.trading.app.repository.JournalEntryRepository
import com.trading.app.repository.JournalLineRepository
import com.trading.app.repository.TransactionRepository
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Lazy
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.RoundingMode
import java.time.LocalDate

@Service
class InventoryService {

    private static final Logger log = LoggerFactory.getLogger(InventoryService.class)

    @PackageScope final InventoryRepository inventoryRepository
    @PackageScope final TransactionRepository transactionRepository
    @PackageScope final com.trading.app.repository.InvoiceLineItemRepository invoiceLineItemRepository
    @PackageScope final AccountRepository accountRepository
    @PackageScope final JournalService journalService
    @PackageScope final JournalEntryRepository journalEntryRepository
    // @Lazy: FinancialYearService sits higher in the service graph; avoids a constructor cycle.
    @Autowired @Lazy FinancialYearService financialYearService
    @Autowired JournalLineRepository journalLineRepository
    @Autowired CreditDebitNoteRepository noteRepository
    @Autowired @Lazy InventoryService self      // one database transaction per product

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
     * cost of the sales made after it. Sales of a closed year keep the cost they were closed with, and bills entered later
     * never come before them, whatever date they carry.
     * Goods returned with a credit or debit note go back at the value their own bill moved them at.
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
     * Cost of each sale and return of a closed year, worked out from the bills as they stand. Take it before a change and hand it to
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
        Map<String, List> posted = postedCosts(moves.findAll { it.ref }*.ref)
        Map<String, BigDecimal> closedCosts = [:]
        Map<String, Boolean> closedYear = [:].withDefault { String year -> financialYearService.isClosed(year) }

        Closure move = { Map m ->
            BigDecimal average = m.incoming ? null : (value * m.quantity).divide(quantity, 20, RoundingMode.HALF_UP)
            BigDecimal worth = m.of ? returnedValue(m) : (m.incoming ? m.value : average)
            if (m.of && !m.incoming && worth > value) worth = average       // most of that purchase is sold: never below zero
            if (m.ref && closedYear[m.year as String]) {
                m.closed = true
                closedCosts[m.ref as String] = money(worth)
                worth = posted[m.ref]?.get(1) ?: 0.0G
            }
            quantity += m.incoming ? m.quantity : -m.quantity
            BigDecimal before = value
            value += m.incoming ? worth : -worth
            if (!m.incoming && quantity.signum() == 0 && !m.closed && before.signum() > 0) value = 0.0G
            // Only the posted cost is in paise; the value keeps its fractions, so one sale of 10 costs the same as two of 5.
            m.cost = m.incoming ? money(value) - money(before) : money(before) - money(value)
        }
        // A sale dated before its stock arrived waits, and is costed when enough has come in; goods returned from it wait with it.
        // While a sale of a closed year waits, so does every bill entered after that year was closed: it was costed without them.
        List<Map> waiting = []
        Map<String, Date> closedAt = moves.findAll { it.closedAt }.collectEntries { [it.year, it.closedAt] }
        Closure held = { Map m -> m.entered && waiting.any { Map w -> closedAt[w.year] && closedYear[w.year] && m.entered.after(closedAt[w.year]) } }
        Closure ready = { Map m -> (m.incoming ? (!m.of || m.of.cost != null) : m.quantity <= quantity) && !held(m) }
        Closure moveReady = {
            for (Map next = waiting.find(ready); next != null; next = waiting.find(ready)) {
                waiting.removeElement(next)
                move(next)
            }
        }
        moves.each { Map m -> waiting << m; moveReady() }
        // The stock it was closed with is gone again: what came in later has to do.
        if (waiting && closedAt) { closedAt.clear(); moveReady() }
        return [moves: moves, quantity: quantity, value: value, waiting: waiting, posted: posted, closedCosts: closedCosts]
    }

    // The returned part of what the bill itself put into or took out of stock. Counted from the first return on, so that
    // returning everything in any number of notes gives back exactly what the bill moved.
    private static BigDecimal returnedValue(Map note) {
        Map bill = note.of
        BigDecimal before = bill.returned ?: 0.0G
        bill.returned = before + note.quantity
        Closure part = { BigDecimal q -> money((bill.cost * q).divide(bill.quantity, 20, RoundingMode.HALF_UP)) }
        return part(bill.returned) - part(before)
    }

    private static BigDecimal money(BigDecimal amount) { amount.setScale(2, RoundingMode.HALF_UP) }

    // The number shown to the owner: the typed bill number, else a sale's own {FY}/{sequence}.
    // Mirrors Transaction.getBillNumber, but from the flat stock-move projection.
    private static String billNumber(TransactionType type, String invoiceNumber, String year, java.time.LocalDateTime date, Long fySequence) {
        if (invoiceNumber?.trim()) return invoiceNumber.trim()
        if (type != TransactionType.SALE || fySequence == null) return null
        return "${year ?: com.trading.app.util.FinancialYears.labelOf(date.toLocalDate())}/${fySequence}"
    }

    // Every purchase, sale and return of the product, oldest first. ref = its cost voucher (no screen creates line items).
    private List<Map> movementsOf(Product product) {
        Closure move = { Long id, def date, TransactionType type, BigDecimal quantity, BigDecimal rate, BigDecimal discount, String number, String year, String ref, Date entered, Date closedAt ->
            boolean incoming = type == TransactionType.PURCHASE
            [id: id, date: date.toLocalDate(), incoming: incoming, quantity: quantity ?: 0.0G, value: incoming ? stockCost(quantity, rate, discount) : 0.0G,
             number: number, year: year, ref: incoming ? null : ref, entered: entered, closedAt: closedAt]
        }
        List<Map> moves = transactionRepository.findStockMoves(product.id).collect { Object[] r ->
            move(r[0], r[1], r[2], r[3], r[4], r[5], billNumber((TransactionType) r[2], (String) r[6], (String) r[7], (java.time.LocalDateTime) r[1], (Long) r[10]), r[7], "cogs:${r[0]}" as String, r[8], r[9])
        }
        if (invoiceLineItemRepository.count() > 0L) TransactionType.values().each { type ->
            invoiceLineItemRepository.findByProductIdAndTransactionType(product.id, type).findAll { it.transaction.cancelledAt == null }.each {
                moves << move(it.transaction.id, it.transaction.transactionDate, type, it.quantity, it.rate, it.discountAmount, null, null, null, null, null)
            }
        }
        Map<Long, Map> bills = moves.collectEntries { [it.id, it] }
        noteRepository.findReturns(product.id).each { Object[] r ->
            Map bill = bills[r[3] as Long]
            moves << [id: r[0], date: r[1], incoming: !bill.incoming, quantity: r[2], of: bill, number: r[4], year: r[5], ref: "stockReturn:${r[0]}" as String, entered: r[6]]
        }
        return moves.sort { a, b -> a.date <=> b.date ?: (a.of ? 1 : 0) <=> (b.of ? 1 : 0) ?: a.id <=> b.id }
    }

    /** cost voucher reference → [date, amount] as posted now. */
    private Map<String, List> postedCosts(List<String> refs) {
        Map<String, List> posted = [:]
        refs.collate(1000).each { part -> journalLineRepository.sumDebitsBySourceRef(part).each { Object[] r -> posted[r[0] as String] = [r[1], r[2]] } }
        return posted
    }

    //   sale                 Dr Cost of Goods Sold / Cr Inventory
    //   customer's return    Dr Inventory / Cr Cost of Goods Sold
    //   return to supplier   Dr Purchases / Cr Inventory (the note credits Purchases with what the supplier gives back)
    // Only vouchers whose amount or date changed are touched.
    private void postCosts(List<Map> moved, Map<String, List> posted) {
        def changed = moved.findAll { Map s ->
            def now = posted[s.ref]
            now == null ? s.cost > 0 : (now[0] != s.date || now[1].compareTo(s.cost) != 0)
        }
        if (changed.isEmpty()) return
        journalService.chartOfAccountsSeeder.ensureSeededForCurrentTenant()
        Account cogs      = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("Cost of Goods Sold")
        Account purchases = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("Purchases")
        Account inventory = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("Inventory")
        Map<String, JournalEntry> vouchers = [:]
        changed.findAll { posted[it.ref] }*.ref.collate(1000).each { part -> journalEntryRepository.findWithLinesBySourceRefIn(part).each { vouchers[it.sourceRef] = it } }
        changed.each { Map s ->
            def voucher = vouchers[s.ref]
            if (s.cost <= 0) {
                if (voucher) journalEntryRepository.delete(voucher)
                return
            }
            String narration = "${s.of ? 'Goods returned,' : 'COGS for sale'} ${s.number ?: ('#' + s.id)} @ ₹${s.cost.divide(s.quantity, 2, RoundingMode.HALF_UP)}/unit"
            if (voucher) {
                voucher.entryDate = s.date
                voucher.narration = narration
                voucher.lines.each { if (it.debit > 0) it.debit = s.cost else it.credit = s.cost }
                journalEntryRepository.save(voucher)
            } else {
                Account from = s.incoming ? cogs : inventory, to = s.incoming ? inventory : (s.of ? purchases : cogs)
                journalService.post(
                    VoucherType.JOURNAL, s.date, narration,
                    [ journalService.debit(to, s.cost), journalService.credit(from, s.cost) ],
                    null, s.ref as String, s.year)
            }
        }
    }

    // Net of discount, excluding GST: the same value the purchase voucher books into the Inventory ledger
    // (BillVoucherService.taxableValueForStock), so cost of goods sold takes out what was put in.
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
        inventoryRepository.findQuantity(product) ?: 0.0
    }

    // Max quantity available for a brand-new sale.
    BigDecimal availableForNewSale(Product product) {
        getQuantity(product)
    }

    // Max quantity available when editing an existing sale: what is on hand and what that sale itself took out.
    BigDecimal availableForEditSale(Product product, Long editedTransactionId) {
        if (product == null) return 0.0
        def edited = transactionRepository.findById(editedTransactionId).orElse(null)
        boolean ownGoods = edited?.type == TransactionType.SALE && edited.product?.id == product.id && edited.cancelledAt == null
        return getQuantity(product) + (ownGoods ? edited.quantity : 0.0G)
    }

    /**
     * Work out the stock of the signed-in firm again wherever its value is empty: after the update that emptied it, and
     * after a backup from before it. A product whose bills do not add up keeps quantity × average price and is named in the log.
     */
    void fillEmptyStockValues() {
        inventoryRepository.findByStockValueIsNull().each { Inventory row ->
            try {
                self.recalculate(row.product)
            } catch (ValidationException e) {
                log.warn("Stock value of product {} not brought up to date: {}", row.product?.id, e.message)
            }
        }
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
