package com.trading.app.service

import com.trading.app.entity.PaymentType
import com.trading.app.repository.*
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate

@Service
@Transactional
class ReportService {

    @Autowired TransactionRepository transactionRepository
    @Autowired PartyRepository partyRepository
    @Autowired ProductRepository productRepository
    @Autowired InventoryRepository inventoryRepository
    @Autowired CashPaymentRepository cashPaymentRepository

    Map getEnhancedReports(LocalDate fromDate, LocalDate toDate) {

    def transactions = transactionRepository.findByTransactionDateBetween(fromDate, toDate)
    def cashPayments = cashPaymentRepository.findByPaymentDateBetween(fromDate, toDate)

    // ================= PROFIT CALCULATION =================

    def salesTransactions = transactions.findAll { it.type == "SALE" }
    def purchaseTransactions = transactions.findAll { it.type == "PURCHASE" }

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
            (grossProfit / totalSalesRevenue * 100) : 0.0


    // ================= CURRENT STOCK VALUE =================

    def currentInventory = inventoryRepository.findAll()
    BigDecimal currentStockValue = currentInventory.sum {
        it.quantity * it.averagePrice
    } ?: 0.0


    // ================= CASH MOVEMENT =================

    BigDecimal cashFromSales = 0.0
    BigDecimal cashForPurchases = 0.0

    transactions.each { transaction ->
        transaction.paymentHistory?.each { payment ->
            if (payment?.paymentMode == "CASH") {
                if (transaction.type == "SALE") {
                    cashFromSales += payment.amount ?: 0.0
                } else if (transaction.type == "PURCHASE") {
                    cashForPurchases += payment.amount ?: 0.0
                }
            }
        }
    }

    BigDecimal advanceReceived = cashPayments.findAll {
        it.type?.toString() == "RECEIVED"
    }.sum { it.amount } ?: 0.0

    BigDecimal advancePaid = cashPayments.findAll {
        it.type?.toString() == "PAID"
    }.sum { it.amount } ?: 0.0

    BigDecimal totalCashIn = cashFromSales + advanceReceived
    BigDecimal totalCashOut = cashForPurchases + advancePaid
    BigDecimal netCashFlow = totalCashIn - totalCashOut


    // ================= OUTSTANDING =================

    def allParties = partyRepository.findAll()

    def debtors = []
    def creditors = []

    allParties.each { party ->

        def partyTransactions = transactionRepository.findByPartyId(party.id)

        BigDecimal saleDue = partyTransactions
                .findAll { it.type == "SALE" }
                .sum { it.dueAmount } ?: 0.0

        BigDecimal purchaseDue = partyTransactions
                .findAll { it.type == "PURCHASE" }
                .sum { it.dueAmount } ?: 0.0

        if (party.type == "BUYER") {

            if (saleDue > 0) {
                debtors << [name: party.name, due: saleDue]
            }

        } else if (party.type == "SUPPLIER") {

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

            cashFlow: [
                    cashFromSales   : cashFromSales,
                    advanceReceived : advanceReceived,
                    totalCashIn     : totalCashIn,
                    cashForPurchases: cashForPurchases,
                    advancePaid     : advancePaid,
                    totalCashOut    : totalCashOut,
                    netCashFlow     : netCashFlow
            ],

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
        def cashPayments = cashPaymentRepository.findByPaymentDateBetween(fromDate, toDate)
        def transactions = transactionRepository.findByTransactionDateBetween(fromDate, toDate)

        // Calculate cash received from advance payments
        def advanceReceived = cashPayments.findAll {
            it.type == PaymentType.RECEIVED
        }.sum { it.amount } ?: 0.0

        // Calculate cash received from transaction payments
        def transactionPaymentsReceived = transactions.findAll {
            it.type == "SALE" && it.paymentHistory != null
        }.sum { transaction ->
            transaction.paymentHistory.sum { payment -> payment.amount } ?: 0.0
        } ?: 0.0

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
                transactionPayments: getTransactionPaymentsDetail(transactions, "SALE")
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
                totalPurchaseAmount: allTransactions.findAll { it.type == "PURCHASE" }.sum { it.amount } ?: 0.0,
                totalSaleAmount: allTransactions.findAll { it.type == "SALE" }.sum { it.amount } ?: 0.0
            ]
        ]
    }

    private Map getInventorySnapshot(LocalDate date) {
        def products = productRepository.findAll()
        def snapshot = products.collect { product ->
            // Get inventory state for the given date
            def transactionsUntilDate = transactionRepository.findByTransactionDateBetween(
                LocalDate.of(2020, 1, 1), date // From beginning to target date
            ).findAll { it.product.id == product.id }

            def purchases = transactionsUntilDate.findAll { it.type == "PURCHASE" }.sum { it.quantity } ?: 0.0
            def sales = transactionsUntilDate.findAll { it.type == "SALE" }.sum { it.quantity } ?: 0.0
            def quantity = purchases - sales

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
        def transactions = transactionRepository.findByTransactionDateBetween(fromDate, toDate)

        def purchases = transactions.findAll { it.type == "PURCHASE" }
        def sales = transactions.findAll { it.type == "SALE" }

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

    private List getTransactionPaymentsDetail(List transactions, String type) {
        return transactions.findAll { it.type == type && it.paymentHistory != null }.collect { transaction ->
            def totalPaid = transaction.paymentHistory.sum { it.amount } ?: 0.0
            return [
                transaction: transaction,
                totalPaid: totalPaid,
                paymentDetails: transaction.paymentHistory
            ]
        }
    }

    Map getDailyLedger(LocalDate fromDate, LocalDate toDate) {

    // -----------------------------
    // TRANSACTIONS
    // -----------------------------
    def transactions = transactionRepository
            .findByTransactionDateBetween(fromDate, toDate)

    def purchases = transactions.findAll { it.type == "PURCHASE" }
    def sales = transactions.findAll { it.type == "SALE" }

    BigDecimal totalPurchaseAmount = purchases.sum { it.amount } ?: 0G
    BigDecimal totalSaleAmount = sales.sum { it.amount } ?: 0G

    BigDecimal purchaseQty = purchases.sum { it.quantity } ?: 0G
    BigDecimal saleQty = sales.sum { it.quantity } ?: 0G


    // -----------------------------
    // CASH PAYMENTS
    // -----------------------------
    def cashPayments = cashPaymentRepository
            .findByPaymentDateBetween(fromDate, toDate)

    BigDecimal advanceReceived = cashPayments
            .findAll { it.type.toString() == "RECEIVED" }
            .sum { it.amount } ?: 0G

    BigDecimal advancePaid = cashPayments
            .findAll { it.type.toString() == "PAID" }
            .sum { it.amount } ?: 0G


    // -----------------------------
    // TRANSACTION CASH (PaymentHistory)
    // -----------------------------
    BigDecimal saleCashReceived = 0G
    BigDecimal purchaseCashPaid = 0G

    transactions.each { txn ->
        txn.paymentHistory?.each { p ->
            if (p.paymentMode == "CASH") {
                if (txn.type == "SALE") {
                    saleCashReceived += p.amount
                }
                if (txn.type == "PURCHASE") {
                    purchaseCashPaid += p.amount
                }
            }
        }
    }

    BigDecimal totalCashIn = saleCashReceived + advanceReceived
    BigDecimal totalCashOut = purchaseCashPaid + advancePaid
    BigDecimal netCash = totalCashIn - totalCashOut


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