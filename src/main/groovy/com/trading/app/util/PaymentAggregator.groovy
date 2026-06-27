package com.trading.app.util

import com.trading.app.entity.CashPayment
import com.trading.app.entity.PaymentMode
import com.trading.app.entity.PaymentType
import com.trading.app.entity.Transaction
import com.trading.app.entity.TransactionType
import org.springframework.stereotype.Component

@Component
class PaymentAggregator {

    /**
     * Get cash flow (received/paid) for a period from transactions and cash payments.
     */
    Map getCashFlowForPeriod(List<Transaction> transactions, List<CashPayment> cashPayments) {
        BigDecimal cashFromSales = 0.0
        BigDecimal cashForPurchases = 0.0

        // Cash from transaction payments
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

        BigDecimal advanceReceived = realCashPayments.findAll {
            it.type == PaymentType.RECEIVED
        }.sum { it.amount } ?: 0.0

        BigDecimal advancePaid = realCashPayments.findAll {
            it.type == PaymentType.PAID
        }.sum { it.amount } ?: 0.0

        BigDecimal totalCashIn = cashFromSales + advanceReceived
        BigDecimal totalCashOut = cashForPurchases + advancePaid
        BigDecimal netCashFlow = totalCashIn - totalCashOut

        return [
            cashFromSales: cashFromSales,
            cashForPurchases: cashForPurchases,
            advanceReceived: advanceReceived,
            advancePaid: advancePaid,
            totalCashIn: totalCashIn,
            totalCashOut: totalCashOut,
            netCashFlow: netCashFlow
        ]
    }
}
