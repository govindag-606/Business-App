package com.trading.app.util

import com.trading.app.entity.CashPayment
import com.trading.app.entity.PaymentHistory
import com.trading.app.entity.PaymentType
import com.trading.app.entity.Transaction
import org.springframework.stereotype.Component

@Component
class PaymentAggregator {

    /**
     * Aggregate cash payments by payment type (RECEIVED/PAID).
     */
    Map aggregateCashPaymentsByMode(List<CashPayment> payments) {
        Map result = [received: 0.0, paid: 0.0]

        payments.each { payment ->
            if (payment.type?.toString() == "RECEIVED") {
                result.received = (result.received ?: 0.0) + (payment.amount ?: 0.0)
            } else if (payment.type?.toString() == "PAID") {
                result.paid = (result.paid ?: 0.0) + (payment.amount ?: 0.0)
            }
        }

        return result
    }

    /**
     * Aggregate transaction payments by mode (CASH, ADVANCE, CHECK, etc.).
     */
    Map aggregateTransactionPaymentsByMode(List<Transaction> transactions, String transactionType) {
        Map result = [CASH: 0.0, ADVANCE: 0.0, CHECK: 0.0, OTHER: 0.0]

        transactions.findAll { it.type == transactionType }.each { transaction ->
            transaction.paymentHistory?.each { payment ->
                String mode = payment.paymentMode ?: "OTHER"
                result[mode] = (result[mode] ?: 0.0) + (payment.amount ?: 0.0)
            }
        }

        return result
    }

    /**
     * Calculate total paid amount for a single transaction.
     */
    BigDecimal calculateTotalPaid(Transaction transaction) {
        return (transaction.paymentHistory?.sum { it.amount } ?: 0.0) as BigDecimal
    }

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

        // Cash from advance payments
        BigDecimal advanceReceived = cashPayments.findAll {
            it.type?.toString() == "RECEIVED"
        }.sum { it.amount } ?: 0.0

        BigDecimal advancePaid = cashPayments.findAll {
            it.type?.toString() == "PAID"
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

    /**
     * Get transaction payment details grouped by payment mode.
     */
    Map getTransactionPaymentDetails(Transaction transaction) {
        Map details = [:]

        (transaction.paymentHistory ?: []).each { payment ->
            String mode = payment.paymentMode ?: "OTHER"
            if (!details[mode]) {
                details[mode] = [amount: 0.0, count: 0, payments: []]
            }
            details[mode].amount += payment.amount ?: 0.0
            details[mode].count += 1
            details[mode].payments << [
                date: payment.paymentDate,
                amount: payment.amount,
                account: payment.account?.name,
                notes: payment.notes
            ]
        }

        return details
    }

    /**
     * Aggregate payments for report by account.
     */
    Map aggregatePaymentsByAccount(List<PaymentHistory> payments) {
        Map result = [:]

        payments.each { payment ->
            String accountName = payment.account?.name ?: "Unknown"
            if (!result[accountName]) {
                result[accountName] = [amount: 0.0, count: 0]
            }
            result[accountName].amount += payment.amount ?: 0.0
            result[accountName].count += 1
        }

        return result
    }
}
