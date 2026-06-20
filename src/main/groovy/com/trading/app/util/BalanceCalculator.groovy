package com.trading.app.util

import com.trading.app.entity.Party
import com.trading.app.entity.Transaction
import org.springframework.stereotype.Component

@Component
class BalanceCalculator {

    /**
     * Recalculate party's current balance from transactions.
     * For SUPPLIER: balance = -purchaseDue (we owe them)
     * For BUYER: balance = saleDue (they owe us)
     * For BOTH: balance = saleDue - purchaseDue
     * For CASH_ONLY: balance = 0.0 (no inventory transactions allowed)
     */
    void recalculatePartyBalance(Party party, List<Transaction> transactions) {
        // CASH_ONLY parties don't do inventory transactions; currentBalance stays 0
        if (party.type == "CASH_ONLY") {
            party.currentBalance = 0.0
            party.lastUpdated = new Date()
            return
        }

        BigDecimal purchaseDue = (transactions.findAll { it.type == "PURCHASE" }.sum { it.dueAmount } ?: 0.0) as BigDecimal
        BigDecimal saleDue = (transactions.findAll { it.type == "SALE" }.sum { it.dueAmount } ?: 0.0) as BigDecimal

        if (party.type == "SUPPLIER") {
            party.currentBalance = -purchaseDue
        } else if (party.type == "BUYER") {
            party.currentBalance = saleDue
        } else { // BOTH
            party.currentBalance = saleDue - purchaseDue
        }

        party.lastUpdated = new Date()
    }

    /**
     * Calculate net position (last 30 days or custom period).
     */
    Map calculateNetPosition(Party party, List<Transaction> transactions, int periodDays = 30) {
        BigDecimal purchaseTotal = (transactions.findAll { it.type == "PURCHASE" }.sum { it.amount } ?: 0.0) as BigDecimal
        BigDecimal saleTotal = (transactions.findAll { it.type == "SALE" }.sum { it.amount } ?: 0.0) as BigDecimal
        BigDecimal purchasePaid = (transactions.findAll { it.type == "PURCHASE" }.sum { it.paidAmount } ?: 0.0) as BigDecimal
        BigDecimal salePaid = (transactions.findAll { it.type == "SALE" }.sum { it.paidAmount } ?: 0.0) as BigDecimal

        BigDecimal netOutstanding = party.type == "SUPPLIER" ? (purchaseTotal - purchasePaid)
                                  : party.type == "BUYER" ? (saleTotal - salePaid)
                                  : (saleTotal - salePaid) - (purchaseTotal - purchasePaid)

        return [
            party: party,
            purchaseTotal: purchaseTotal,
            saleTotal: saleTotal,
            purchasePaid: purchasePaid,
            salePaid: salePaid,
            netOutstanding: netOutstanding,
            period: "${periodDays} days"
        ]
    }

    /**
     * Calculate party's settlement/clearance status.
     */
    Map calculateSettlementStatus(Party party, List<Transaction> transactions) {
        BigDecimal totalDue = (transactions.sum { it.dueAmount } ?: 0.0) as BigDecimal
        BigDecimal totalPaid = (transactions.sum { it.paidAmount } ?: 0.0) as BigDecimal
        BigDecimal totalAmount = (transactions.sum { it.amount } ?: 0.0) as BigDecimal
        BigDecimal advanceBalance = party.advanceBalance ?: 0.0

        BigDecimal settlementAmount = totalDue - advanceBalance
        BigDecimal percentSettled = totalAmount > 0 ? ((totalPaid / totalAmount) * 100).setScale(2, BigDecimal.ROUND_HALF_UP) : 0.0

        return [
            party: party,
            totalAmount: totalAmount,
            totalPaid: totalPaid,
            totalDue: totalDue,
            advanceBalance: advanceBalance,
            settlementAmount: settlementAmount,
            percentSettled: percentSettled,
            status: percentSettled == 100.0 ? "FULLY_SETTLED" :
                    percentSettled == 0.0 ? "PENDING" : "PARTIALLY_SETTLED"
        ]
    }

    /**
     * Calculate balances grouped by transaction type.
     */
    Map calculateBalancesByType(Party party, List<Transaction> transactions) {
        List<Transaction> purchases = transactions.findAll { it.type == "PURCHASE" }
        List<Transaction> sales = transactions.findAll { it.type == "SALE" }

        BigDecimal purchaseDue = (purchases.sum { it.dueAmount } ?: 0.0) as BigDecimal
        BigDecimal saleDue = (sales.sum { it.dueAmount } ?: 0.0) as BigDecimal

        return [
            purchaseDue: purchaseDue,
            saleDue: saleDue,
            purchaseCount: purchases.size(),
            saleCount: sales.size(),
            netDue: saleDue - purchaseDue
        ]
    }

    /**
     * Sum transaction dues by type.
     */
    BigDecimal sumTransactionsDue(List<Transaction> transactions, String type) {
        return (transactions.findAll { it.type == type }.sum { it.dueAmount } ?: 0.0) as BigDecimal
    }
}
