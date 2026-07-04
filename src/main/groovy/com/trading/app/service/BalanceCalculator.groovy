package com.trading.app.service

import com.trading.app.entity.party.Party
import com.trading.app.entity.ledger.Transaction
import com.trading.app.entity.ledger.TransactionType
import com.trading.app.entity.party.PartyType
import org.springframework.stereotype.Component

@Component
class BalanceCalculator {

    /**
     * Recalculate party's current balance from transactions.
     * For SUPPLIER: balance = -purchaseDue (we owe them)
     * For BUYER: balance = saleDue (they owe us)
     * For BOTH: balance = saleDue - purchaseDue
     */
    void recalculatePartyBalance(Party party, List<Transaction> transactions) {
        // Defensive: derive paidAmount + dueAmount from each transaction's actual
        // paymentHistory before summing. The persisted dueAmount column can drift
        // (e.g. a transaction was inserted before its child payments were cascaded,
        // leaving the parent row with a stale paid/due) — this guarantees the sum
        // reflects current payments regardless. Must run inside an open session
        // since paymentHistory is LAZY; all callers are @Transactional.
        transactions.each { t ->
            t.paymentHistory?.size()      // force-load lazy collection
            t.updatePaymentState()        // recompute paidAmount + dueAmount in-memory
        }
        BigDecimal purchaseDue = (transactions.findAll { it.type == TransactionType.PURCHASE }.sum { it.dueAmount } ?: 0.0) as BigDecimal
        BigDecimal saleDue = (transactions.findAll { it.type == TransactionType.SALE }.sum { it.dueAmount } ?: 0.0) as BigDecimal

        if (party.type == PartyType.SUPPLIER) {
            party.currentBalance = -purchaseDue
        } else if (party.type == PartyType.BUYER) {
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
        BigDecimal purchaseTotal = (transactions.findAll { it.type == TransactionType.PURCHASE }.sum { it.amount } ?: 0.0) as BigDecimal
        BigDecimal saleTotal = (transactions.findAll { it.type == TransactionType.SALE }.sum { it.amount } ?: 0.0) as BigDecimal
        BigDecimal purchasePaid = (transactions.findAll { it.type == TransactionType.PURCHASE }.sum { it.paidAmount } ?: 0.0) as BigDecimal
        BigDecimal salePaid = (transactions.findAll { it.type == TransactionType.SALE }.sum { it.paidAmount } ?: 0.0) as BigDecimal

        BigDecimal netOutstanding = party.type == PartyType.SUPPLIER ? (purchaseTotal - purchasePaid)
                                  : party.type == PartyType.BUYER ? (saleTotal - salePaid)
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
        // Use .divide with explicit scale to avoid ArithmeticException on non-terminating decimals (e.g. 1/3).
        BigDecimal percentSettled = totalAmount > 0
            ? totalPaid.divide(totalAmount, 6, BigDecimal.ROUND_HALF_UP).multiply(100G).setScale(2, BigDecimal.ROUND_HALF_UP)
            : 0.0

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
        List<Transaction> purchases = transactions.findAll { it.type == TransactionType.PURCHASE }
        List<Transaction> sales = transactions.findAll { it.type == TransactionType.SALE }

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
    BigDecimal sumTransactionsDue(List<Transaction> transactions, TransactionType type) {
        return (transactions.findAll { it.type == type }.sum { it.dueAmount } ?: 0.0) as BigDecimal
    }
}
