package com.trading.app.service
import groovy.transform.PackageScope

import com.trading.app.entity.ledger.PaymentMode
import com.trading.app.entity.ledger.PaymentType
import com.trading.app.entity.ledger.TransactionType
import com.trading.app.repository.*
import com.trading.app.util.AppConstants
import com.trading.app.service.BalanceCalculator
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate

@Service
@Transactional
class ReportService {

    @PackageScope final TransactionRepository transactionRepository
    @PackageScope final ProductRepository productRepository
    @PackageScope final InventoryRepository inventoryRepository
    @PackageScope final CashPaymentRepository cashPaymentRepository
    @PackageScope final BalanceCalculator balanceCalculator
    // NEW-P: journal-sourced totals so dashboard + daily-ledger agree with P&L.
    @PackageScope final LedgerReportService ledgerReportService

    ReportService(TransactionRepository transactionRepository, ProductRepository productRepository, InventoryRepository inventoryRepository, CashPaymentRepository cashPaymentRepository, BalanceCalculator balanceCalculator, LedgerReportService ledgerReportService) {
        this.transactionRepository = transactionRepository
        this.productRepository = productRepository
        this.inventoryRepository = inventoryRepository
        this.cashPaymentRepository = cashPaymentRepository
        this.balanceCalculator = balanceCalculator
        this.ledgerReportService = ledgerReportService
    }

    // ===== CACHE HELPERS =====

    private List excludeOpeningPayments(List cashPayments) {
        cashPayments?.findAll { it.paymentMode != PaymentMode.OPENING } ?: []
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
        BigDecimal totalCashIn = (cashFromSales + advanceReceived).setScale(2, java.math.RoundingMode.HALF_UP)
        BigDecimal totalCashOut = (cashForPurchases + advancePaid).setScale(2, java.math.RoundingMode.HALF_UP)
        return [
            cashFromSales: cashFromSales, cashForPurchases: cashForPurchases,
            advanceReceived: advanceReceived, advancePaid: advancePaid,
            totalCashIn: totalCashIn, totalCashOut: totalCashOut,
            netCashFlow: (totalCashIn - totalCashOut).setScale(2, java.math.RoundingMode.HALF_UP)
        ]
    }

    Map getFinancialSummaryData(LocalDate fromDate, LocalDate toDate) {
        def cashPayments = excludeOpeningPayments(cashPaymentRepository.findByPaymentDateBetween(fromDate, toDate))
        def transactions = transactionRepository.findByCancelledAtIsNullAndTransactionDateBetween(fromDate.atStartOfDay(), toDate.atTime(AppConstants.END_OF_DAY_HOUR, AppConstants.END_OF_DAY_MINUTE, AppConstants.END_OF_DAY_SECOND))

        def cashReceivedData = extractCashReceivedData(cashPayments, transactions)
        def stockMovements = calculateStockMovement(fromDate, toDate)
        def allTransactions = transactions.sort { it.transactionDate }

        return [
            fromDate: fromDate,
            toDate: toDate,
            cashReceived: cashReceivedData,
            stockMovement: [
                startInventory: getInventorySnapshot(fromDate.minusDays(1)),
                endInventory: getInventorySnapshot(toDate),
                purchases: stockMovements.purchases,
                sales: stockMovements.sales,
                purchaseQuantity: stockMovements.purchaseQuantity ?: 0.0,
                saleQuantity: stockMovements.saleQuantity ?: 0.0,
                netMovement: stockMovements.netMovement
            ],
            transactions: allTransactions,
            summary: [
                totalTransactions: allTransactions.size(),
                totalPurchaseAmount: allTransactions.findAll { it.type == TransactionType.PURCHASE }.sum { it.amount } ?: 0.0,
                totalSaleAmount: allTransactions.findAll { it.type == TransactionType.SALE }.sum { it.amount } ?: 0.0
            ]
        ]
    }

    private Map getInventorySnapshot(LocalDate date) {
        def products = productRepository.findAll()
        def allTransactionsUntilDate = transactionRepository.findByCancelledAtIsNullAndTransactionDateBetween(
            AppConstants.DATA_EPOCH.atStartOfDay(), date.atTime(AppConstants.END_OF_DAY_HOUR, AppConstants.END_OF_DAY_MINUTE, AppConstants.END_OF_DAY_SECOND))

        def snapshot = products.collect { product ->
            def transactionsForProduct = allTransactionsUntilDate.findAll { it.product.id == product.id }

            def opening = product.openingStock ?: 0.0
            def purchases = transactionsForProduct.findAll { it.type == TransactionType.PURCHASE }.sum { it.quantity } ?: 0.0
            def sales = transactionsForProduct.findAll { it.type == TransactionType.SALE }.sum { it.quantity } ?: 0.0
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
        def transactions = transactionRepository.findByCancelledAtIsNullAndTransactionDateBetween(fromDate.atStartOfDay(), toDate.atTime(AppConstants.END_OF_DAY_HOUR, AppConstants.END_OF_DAY_MINUTE, AppConstants.END_OF_DAY_SECOND))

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
        def transactions = transactionRepository.findByCancelledAtIsNullAndTransactionDateBetween(fromDate.atStartOfDay(), toDate.atTime(AppConstants.END_OF_DAY_HOUR, AppConstants.END_OF_DAY_MINUTE, AppConstants.END_OF_DAY_SECOND))

        def purchases = transactions.findAll { it.type == TransactionType.PURCHASE }
        def sales = transactions.findAll { it.type == TransactionType.SALE }
        def cashPayments = excludeOpeningPayments(cashPaymentRepository.findByPaymentDateBetween(fromDate, toDate))

        Map cashFlowData = getCashFlowForPeriod(transactions, cashPayments)
        def inventory = inventoryRepository.findAll()

        // NEW-P (owner-approved 2026-12-30): same window, but the totals sourced from
        // journal_line so expense/income/CN-DN flows are reflected consistently with the
        // P&L and Balance Sheet. The legacy transaction-based figures stay for stock /
        // cash views whose semantics live in the entity tables, not in the journal.
        Map pnl = ledgerReportService.getProfitAndLoss(fromDate, toDate)

        return [
            fromDate: fromDate,
            toDate: toDate,
            purchases: purchases,
            sales: sales,
            totalPurchaseAmount: purchases.sum { it.amount } ?: 0G,
            totalSaleAmount: sales.sum { it.amount } ?: 0G,
            purchaseQty: purchases.sum { it.quantity } ?: 0G,
            saleQty: sales.sum { it.quantity } ?: 0G,
            cash: [
                saleCashReceived: cashFlowData.cashFromSales,
                purchaseCashPaid: cashFlowData.cashForPurchases,
                advanceReceived: cashFlowData.advanceReceived,
                advancePaid: cashFlowData.advancePaid,
                totalCashIn: cashFlowData.totalCashIn,
                totalCashOut: cashFlowData.totalCashOut,
                netCash: cashFlowData.netCashFlow
            ],
            stock: [
                totalQuantity: inventory.sum { it.quantity } ?: 0G,
                totalValue: inventory.sum { it.stockValue ?: it.quantity * it.averagePrice } ?: 0G
            ],
            journal: [
                revenue      : pnl.revenue,
                grossProfit  : pnl.grossProfit,
                incomeTotal  : pnl.incomeTotal,
                expenseTotal : pnl.expenseTotal,
                netProfit    : pnl.netProfit
            ]
        ]
    }

    // ===== EXTRACTED HELPERS (from god-methods) =====

    private Map extractCashReceivedData(List cashPayments, List transactions) {
        def advanceReceived = cashPayments.findAll { it.type == PaymentType.RECEIVED }.sum { it.amount } ?: 0.0
        def transactionPaymentsReceived = transactions.findAll { it.type == TransactionType.SALE && it.paymentHistory != null }
            .sum { it.realCashPaid() } ?: 0.0
        def totalCashReceived = advanceReceived + transactionPaymentsReceived

        return [
            advanceReceived: advanceReceived,
            transactionPaymentsReceived: transactionPaymentsReceived,
            totalCashReceived: totalCashReceived,
            cashPayments: cashPayments.findAll { it.type == PaymentType.RECEIVED },
            transactionPayments: getTransactionPaymentsDetail(transactions, TransactionType.SALE)
        ]
    }
}