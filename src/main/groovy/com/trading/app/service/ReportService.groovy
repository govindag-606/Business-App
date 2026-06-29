package com.trading.app.service

import com.trading.app.entity.PaymentMode
import com.trading.app.entity.PaymentType
import com.trading.app.entity.PartyType
import com.trading.app.entity.TransactionType
import com.trading.app.repository.*
import com.trading.app.util.BalanceCalculator
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate

@Service
@Transactional
class ReportService {

    private final TransactionRepository transactionRepository
    private final PartyRepository partyRepository
    private final ProductRepository productRepository
    private final InventoryRepository inventoryRepository
    private final CashPaymentRepository cashPaymentRepository
    private final BalanceCalculator balanceCalculator

    ReportService(TransactionRepository transactionRepository, PartyRepository partyRepository, ProductRepository productRepository, InventoryRepository inventoryRepository, CashPaymentRepository cashPaymentRepository, BalanceCalculator balanceCalculator) {
        this.transactionRepository = transactionRepository
        this.partyRepository = partyRepository
        this.productRepository = productRepository
        this.inventoryRepository = inventoryRepository
        this.cashPaymentRepository = cashPaymentRepository
        this.balanceCalculator = balanceCalculator
    }

    // ponytail: inlined former util/PaymentAggregator (single-method @Component, 2 callers — both here)
    private Map getCashFlowForPeriod(List transactions, List cashPayments) {
        BigDecimal cashFromSales = 0.0
        BigDecimal cashForPurchases = 0.0
        transactions.each { transaction ->
            transaction.paymentHistory?.each { payment ->
                if (payment?.paymentMode == PaymentMode.CASH) {
                    if (transaction.type == TransactionType.SALE) {
                        cashFromSales += payment.amount ?: 0.0
                    } else if (transaction.type == TransactionType.PURCHASE) {
                        cashForPurchases += payment.amount ?: 0.0
                    }
                }
            }
        }
        // Cash from advance payments — exclude OPENING entries: those represent
        // pre-app historical positions already baked into the firm's opening cash/bank
        // balance, so counting them as period cash movements double-counts.
        def realCashPayments = cashPayments.findAll { it.paymentMode != PaymentMode.OPENING }
        BigDecimal advanceReceived = realCashPayments.findAll { it.type == PaymentType.RECEIVED }.sum { it.amount } ?: 0.0
        BigDecimal advancePaid = realCashPayments.findAll { it.type == PaymentType.PAID }.sum { it.amount } ?: 0.0
        BigDecimal totalCashIn = cashFromSales + advanceReceived
        BigDecimal totalCashOut = cashForPurchases + advancePaid
        return [
            cashFromSales: cashFromSales, cashForPurchases: cashForPurchases,
            advanceReceived: advanceReceived, advancePaid: advancePaid,
            totalCashIn: totalCashIn, totalCashOut: totalCashOut,
            netCashFlow: totalCashIn - totalCashOut
        ]
    }

    Map getEnhancedReports(LocalDate fromDate, LocalDate toDate) {

    def transactions = transactionRepository.findByTransactionDateBetween(fromDate.atStartOfDay(), toDate.atTime(23, 59, 59))
    // Exclude OPENING entries — pre-app historical positions, not real period cash
    def cashPayments = cashPaymentRepository.findByPaymentDateBetween(fromDate, toDate)
            .findAll { it.paymentMode != PaymentMode.OPENING }

    // ================= PROFIT CALCULATION =================

    def salesTransactions = transactions.findAll { it.type == TransactionType.SALE }
    def purchaseTransactions = transactions.findAll { it.type == TransactionType.PURCHASE }

    BigDecimal totalSalesRevenue = salesTransactions.sum { it.amount } ?: 0.0
    BigDecimal totalPurchaseCost = purchaseTransactions.sum { it.amount } ?: 0.0  // period purchases (for display)

    BigDecimal quantitySold = salesTransactions.sum { it.quantity } ?: 0.0

    // Use inventory weighted-average price per product (accurate COGS, not period-only)
    BigDecimal costOfGoodsSold = salesTransactions.sum { sale ->
        def inv = inventoryRepository.findByProduct(sale.product)
        (inv?.averagePrice ?: 0.0) * sale.quantity
    } ?: 0.0

    BigDecimal grossProfit = totalSalesRevenue - costOfGoodsSold
    BigDecimal grossProfitMargin = totalSalesRevenue > 0 ?
            grossProfit.divide(totalSalesRevenue, 6, BigDecimal.ROUND_HALF_UP).multiply(100G).setScale(2, BigDecimal.ROUND_HALF_UP) : 0.0


    // ================= CURRENT STOCK VALUE =================

    def currentInventory = inventoryRepository.findAll()
    BigDecimal currentStockValue = currentInventory.sum {
        it.quantity * it.averagePrice
    } ?: 0.0


    // ================= CASH MOVEMENT =================

    Map cashFlow = getCashFlowForPeriod(transactions, cashPayments)


    // ================= OUTSTANDING =================

    def allParties = partyRepository.findAll()

    def debtors = []
    def creditors = []

    allParties.each { party ->

        // Date-bound outstanding: only transactions up to toDate (otherwise historical reports
        // show current-state outstanding, not the snapshot at the end of the reporting window).
        def toEndOfDay = toDate.atTime(23, 59, 59)
        def partyTransactions = transactionRepository.findByPartyId(party.id)
                .findAll { !it.transactionDate.isAfter(toEndOfDay) }

        BigDecimal saleDue = partyTransactions
                .findAll { it.type == TransactionType.SALE }
                .sum { it.dueAmount } ?: 0.0

        BigDecimal purchaseDue = partyTransactions
                .findAll { it.type == TransactionType.PURCHASE }
                .sum { it.dueAmount } ?: 0.0

        if (party.type == PartyType.BUYER) {

            if (saleDue > 0) {
                debtors << [name: party.name, due: saleDue]
            }

        } else if (party.type == PartyType.SUPPLIER) {

            if (purchaseDue > 0) {
                creditors << [name: party.name, due: purchaseDue]
            }

        } else { // BOTH

            if (saleDue > purchaseDue) {
                debtors << [name: party.name, due: saleDue - purchaseDue]
            } else if (purchaseDue > saleDue) {
                creditors << [name: party.name, due: purchaseDue - saleDue]
            }
        }
    }

    BigDecimal totalDebtors = debtors.sum { it.due } ?: 0.0
    BigDecimal totalCreditors = creditors.sum { it.due } ?: 0.0

    // ================= STOCK ANALYSIS =================

def stockAnalysis = []

    def inventoryItems = inventoryRepository.findAll()

    inventoryItems.each { inventoryItem ->

        def product = inventoryItem.product

        def productSales = salesTransactions.findAll {
            it.product?.id == product?.id
        }

        BigDecimal monthlySalesQty = productSales.sum { it.quantity } ?: 0.0

        stockAnalysis << [
                productName: product.name,
                quantity    : inventoryItem.quantity,
                unit        : product.unit,
                averagePrice: inventoryItem.averagePrice,
                stockValue  : inventoryItem.quantity * inventoryItem.averagePrice,
                monthlySales: monthlySalesQty
        ]
    }


    // ================= RETURN MAP =================

    return [

            fromDate: fromDate,
            toDate  : toDate,

            profit: [
                    totalSalesRevenue : totalSalesRevenue,
                    totalPurchaseCost : totalPurchaseCost,
                    costOfGoodsSold   : costOfGoodsSold,
                    grossProfit       : grossProfit,
                    grossProfitMargin : grossProfitMargin,
                    currentStockValue : currentStockValue
            ],

            cashFlow: cashFlow,

            outstanding: [
                    debtors       : debtors,
                    creditors     : creditors,
                    totalDebtors  : totalDebtors,
                    totalCreditors: totalCreditors
            ],

            stock: [
                    stockAnalysis   : stockAnalysis,
                    totalStockValue : currentStockValue
            ],

            summary: [
                    transactionCount: transactions.size(),
                    hasData         : !transactions.isEmpty()
            ]
    ]
}

    // Add to ReportService.java
    Map getFinancialSummaryData(LocalDate fromDate, LocalDate toDate) {
        // Cash Received Section (Upper Left)
        // Exclude OPENING entries — those are pre-app historical positions, already in
        // the firm's opening bank/cash balance. Counting them as period cash double-counts.
        def cashPayments = cashPaymentRepository.findByPaymentDateBetween(fromDate, toDate)
            .findAll { it.paymentMode != PaymentMode.OPENING }
        def transactions = transactionRepository.findByTransactionDateBetween(fromDate.atStartOfDay(), toDate.atTime(23, 59, 59))

        // Calculate cash received from advance payments
        def advanceReceived = cashPayments.findAll {
            it.type == PaymentType.RECEIVED
        }.sum { it.amount } ?: 0.0

        // Calculate cash received from transaction payments.
        // Exclude ADVANCE-mode rows — those reuse advance already counted as cashPayments above.
        def transactionPaymentsReceived = transactions.findAll {
            it.type == TransactionType.SALE && it.paymentHistory != null
        }.sum { transaction -> transaction.realCashPaid() } ?: 0.0

        def totalCashReceived = advanceReceived + transactionPaymentsReceived

        // Stock Movement Section (Lower Left)
        def inventoryStart = getInventorySnapshot(fromDate.minusDays(1))
        def inventoryEnd = getInventorySnapshot(toDate)
        def stockMovements = calculateStockMovement(fromDate, toDate)

        // Transactions Section (Right)
        def allTransactions = transactions.sort { it.transactionDate }

        return [
            fromDate: fromDate,
            toDate: toDate,

            // Cash Received Data
            cashReceived: [
                advanceReceived: advanceReceived,
                transactionPaymentsReceived: transactionPaymentsReceived,
                totalCashReceived: totalCashReceived,
                cashPayments: cashPayments.findAll { it.type == PaymentType.RECEIVED },
                transactionPayments: getTransactionPaymentsDetail(transactions, TransactionType.SALE)
            ],

            // Stock Movement Data - FIXED: Include purchaseQuantity and saleQuantity
            stockMovement: [
                startInventory: inventoryStart,
                endInventory: inventoryEnd,
                purchases: stockMovements.purchases,
                sales: stockMovements.sales,
                purchaseQuantity: stockMovements.purchaseQuantity ?: 0.0,
                saleQuantity: stockMovements.saleQuantity ?: 0.0,
                netMovement: stockMovements.netMovement
            ],

            // All Transactions
            transactions: allTransactions,

            // Summary
            summary: [
                totalTransactions: allTransactions.size(),
                totalPurchaseAmount: allTransactions.findAll { it.type == TransactionType.PURCHASE }.sum { it.amount } ?: 0.0,
                totalSaleAmount: allTransactions.findAll { it.type == TransactionType.SALE }.sum { it.amount } ?: 0.0
            ]
        ]
    }

    private Map getInventorySnapshot(LocalDate date) {
        def products = productRepository.findAll()
        def snapshot = products.collect { product ->
            // Get inventory state for the given date
            def transactionsUntilDate = transactionRepository.findByTransactionDateBetween(
                LocalDate.of(2020, 1, 1).atStartOfDay(), date.atTime(23, 59, 59) // From beginning to target date
            ).findAll { it.product.id == product.id }

            def opening = product.openingStock ?: 0.0
            def purchases = transactionsUntilDate.findAll { it.type == TransactionType.PURCHASE }.sum { it.quantity } ?: 0.0
            def sales = transactionsUntilDate.findAll { it.type == TransactionType.SALE }.sum { it.quantity } ?: 0.0
            def quantity = opening + purchases - sales

            return [
                productName: product.name,
                quantity: quantity,
                unit: product.unit
            ]
        }

        return [
            date: date,
            products: snapshot,
            totalQuantity: snapshot.sum { it.quantity } ?: 0.0
        ]
    }

    private Map calculateStockMovement(LocalDate fromDate, LocalDate toDate) {
        def transactions = transactionRepository.findByTransactionDateBetween(fromDate.atStartOfDay(), toDate.atTime(23, 59, 59))

        def purchases = transactions.findAll { it.type == TransactionType.PURCHASE }
        def sales = transactions.findAll { it.type == TransactionType.SALE }

        def purchaseQuantity = purchases.sum { it.quantity } ?: 0.0
        def saleQuantity = sales.sum { it.quantity } ?: 0.0
        def netMovement = purchaseQuantity - saleQuantity

        return [
            purchases: purchases,
            sales: sales,
            purchaseQuantity: purchaseQuantity,
            saleQuantity: saleQuantity,
            netMovement: netMovement
        ]
    }

    private List getTransactionPaymentsDetail(List transactions, TransactionType type) {
        return transactions.findAll { it.type == type && it.paymentHistory != null }.collect { transaction ->
            // Exclude ADVANCE-mode rows — they reuse advance already counted in cashPayments,
            // matching the aggregation filter at line 199 to keep detail consistent with totals.
            def nonAdvancePayments = transaction.paymentHistory.findAll { it.paymentMode != PaymentMode.ADVANCE }
            def totalPaid = nonAdvancePayments.sum { it.amount } ?: 0.0
            return [
                transaction: transaction,
                totalPaid: totalPaid,
                paymentDetails: nonAdvancePayments
            ]
        }
    }

    Map getDailyLedger(LocalDate fromDate, LocalDate toDate) {

    // -----------------------------
    // TRANSACTIONS
    // -----------------------------
    def transactions = transactionRepository
            .findByTransactionDateBetween(fromDate.atStartOfDay(), toDate.atTime(23, 59, 59))

    def purchases = transactions.findAll { it.type == TransactionType.PURCHASE }
    def sales = transactions.findAll { it.type == TransactionType.SALE }

    BigDecimal totalPurchaseAmount = purchases.sum { it.amount } ?: 0G
    BigDecimal totalSaleAmount = sales.sum { it.amount } ?: 0G

    BigDecimal purchaseQty = purchases.sum { it.quantity } ?: 0G
    BigDecimal saleQty = sales.sum { it.quantity } ?: 0G


    // -----------------------------
    // CASH FLOW
    // -----------------------------
    // Exclude OPENING entries — pre-app historical positions, not real period cash
    def cashPayments = cashPaymentRepository
            .findByPaymentDateBetween(fromDate, toDate)
            .findAll { it.paymentMode != PaymentMode.OPENING }

    Map cashFlowData = getCashFlowForPeriod(transactions, cashPayments)
    BigDecimal saleCashReceived = cashFlowData.cashFromSales
    BigDecimal purchaseCashPaid = cashFlowData.cashForPurchases
    BigDecimal advanceReceived = cashFlowData.advanceReceived
    BigDecimal advancePaid = cashFlowData.advancePaid
    BigDecimal totalCashIn = cashFlowData.totalCashIn
    BigDecimal totalCashOut = cashFlowData.totalCashOut
    BigDecimal netCash = cashFlowData.netCashFlow


    // -----------------------------
    // STOCK SNAPSHOT
    // -----------------------------
    def inventory = inventoryRepository.findAll()

    BigDecimal currentStockQty = inventory.sum { it.quantity } ?: 0G
    BigDecimal currentStockValue = inventory.sum {
        it.quantity * it.averagePrice
    } ?: 0G


    return [
            fromDate : fromDate,
            toDate   : toDate,

            purchases: purchases,
            sales    : sales,

            totalPurchaseAmount: totalPurchaseAmount,
            totalSaleAmount    : totalSaleAmount,

            purchaseQty: purchaseQty,
            saleQty    : saleQty,

            cash: [
                    saleCashReceived: saleCashReceived,
                    purchaseCashPaid: purchaseCashPaid,
                    advanceReceived : advanceReceived,
                    advancePaid     : advancePaid,
                    totalCashIn     : totalCashIn,
                    totalCashOut    : totalCashOut,
                    netCash         : netCash
            ],

            stock: [
                    totalQuantity: currentStockQty,
                    totalValue   : currentStockValue
            ]
    ]
}
}