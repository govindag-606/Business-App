package com.trading.app.service

import com.trading.app.entity.party.Party
import com.trading.app.entity.ledger.Transaction
import com.trading.app.entity.ledger.TransactionType
import com.trading.app.entity.party.PartyType
import org.springframework.stereotype.Component

@Component
class BalanceCalculator {

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    com.trading.app.repository.CreditDebitNoteRepository noteRepository

    /** Credit notes less debit notes of a party: what it owes us less (or what we owe it more) than its bills say. */
    BigDecimal netCreditNotes(Long partyId) {
        if (noteRepository == null || partyId == null) return 0.0G
        (noteRepository.sumByPartyAndType(partyId, com.trading.app.entity.ledger.NoteType.CREDIT) ?: 0.0G) -
            (noteRepository.sumByPartyAndType(partyId, com.trading.app.entity.ledger.NoteType.DEBIT) ?: 0.0G)
    }

    // Unpaid part of the bills before any note: a note can exceed what is still unpaid, so it is taken off the total.
    private static BigDecimal unpaid(List<Transaction> transactions, TransactionType type) {
        (transactions.findAll { it.type == type }.sum { ((it.amount ?: 0.0G) - (it.paidAmount ?: 0.0G)).max(0.0G) } ?: 0.0G) as BigDecimal
    }

    /**
     * Recalculate party's current balance from transactions, less credit/debit notes.
     * For SUPPLIER: balance = -purchaseDue (we owe them)
     * For BUYER: balance = saleDue (they owe us)
     * For BOTH: balance = saleDue - purchaseDue
     */
    void recalculatePartyBalance(Party party, List<Transaction> transactions) {
        party.currentBalance = balanceOf(party, transactions)
        party.lastUpdated = new Date()
    }

    /** The same figure without touching the party, for pages that only show it. */
    BigDecimal balanceOf(Party party, List<Transaction> transactions) {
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
        BigDecimal purchaseDue = unpaid(transactions, TransactionType.PURCHASE)
        BigDecimal saleDue = unpaid(transactions, TransactionType.SALE)

        BigDecimal due = party.type == PartyType.SUPPLIER ? -purchaseDue : party.type == PartyType.BUYER ? saleDue : saleDue - purchaseDue
        return due - netCreditNotes(party.id)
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
