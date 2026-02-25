package com.trading.app.service

import com.trading.app.entity.Party
import com.trading.app.repository.CashPaymentRepository
import com.trading.app.repository.PartyRepository
import com.trading.app.repository.TransactionRepository
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

import java.time.LocalDate  // ADD THIS IMPORT

@Service
@Transactional
class PartyService {

    @Autowired PartyRepository partyRepository
    @Autowired TransactionRepository transactionRepository
    @Autowired CashPaymentRepository cashPaymentRepository

    Party createParty(Party party) {
        partyRepository.save(party)
    }

    List<Party> getAllParties() {
        partyRepository.findAll()
    }

    // In PartyService.groovy, update the calculateNetPosition method:
    Map calculateNetPosition(Long partyId, LocalDate fromDate = LocalDate.now().minusDays(30),
                           LocalDate toDate = LocalDate.now()) {

        def party = partyRepository.findById(partyId).orElseThrow {
            new RuntimeException("Party not found with id: $partyId")
        }

        def transactions = transactionRepository.findByPartyIdAndTransactionDateBetween(partyId, fromDate, toDate)
        def cashPayments = cashPaymentRepository.findByPartyIdAndPaymentDateBetween(partyId, fromDate, toDate)

        def purchaseTotal = transactions.findAll { it.type == "PURCHASE" }.sum { it.amount } ?: 0.0
        def saleTotal = transactions.findAll { it.type == "SALE" }.sum { it.amount } ?: 0.0
        def purchasePaid = transactions.findAll { it.type == "PURCHASE" }.sum { it.paidAmount } ?: 0.0
        def salePaid = transactions.findAll { it.type == "SALE" }.sum { it.paidAmount } ?: 0.0

        // Calculate net outstanding based ONLY on transactions (ignore advance payments)
        def netOutstanding
        if (party.type == "SUPPLIER") {
            // For SUPPLIER: Positive = We owe them, Negative = They owe us
            netOutstanding = (purchaseTotal - purchasePaid)
        } else if (party.type == "BUYER") {
            // For BUYER: Positive = They owe us, Negative = We owe them
            netOutstanding = (saleTotal - salePaid)
        } else { // BOTH
            // For BOTH: Positive = Net they owe us, Negative = Net we owe them
            netOutstanding = (saleTotal - salePaid) - (purchaseTotal - purchasePaid)
        }
        // Advance balance is separate
        def advanceBalance = party.advanceBalance ?: 0.0

        return [
            party: party,
            period: "$fromDate to $toDate",
            purchaseTotal: purchaseTotal,
            saleTotal: saleTotal,
            purchasePaid: purchasePaid,
            salePaid: salePaid,
            netOutstanding: netOutstanding,  // Only transaction dues
            advanceBalance: party.advanceBalance ?: 0.0,  // Separate advance balance
            transactionCount: transactions.size()
        ]
    }



Map getPartySummary(Long partyId) {

    def party = partyRepository.findById(partyId)
            .orElseThrow { new RuntimeException("Party not found") }

    def transactions = transactionRepository.findByPartyId(party.id)

    BigDecimal totalSales = transactions.findAll { it.type == "SALE" }
            .sum { it.amount } ?: 0G

    BigDecimal totalPurchases = transactions.findAll { it.type == "PURCHASE" }
            .sum { it.amount } ?: 0G

    BigDecimal salesPaid = transactions.findAll { it.type == "SALE" }
            .sum { it.paidAmount } ?: 0G

    BigDecimal purchasePaid = transactions.findAll { it.type == "PURCHASE" }
            .sum { it.paidAmount } ?: 0G

    BigDecimal salesDue = totalSales - salesPaid
    BigDecimal purchaseDue = totalPurchases - purchasePaid

    BigDecimal advanceGiven = party.advanceBalance < 0 ? party.advanceBalance.abs() : 0G
    BigDecimal advanceReceived = party.advanceBalance > 0 ? party.advanceBalance : 0G

    BigDecimal netPosition = salesDue - purchaseDue - party.advanceBalance

    BigDecimal finalPayable = 0G
    BigDecimal finalReceivable = 0G

    if (netPosition < 0) {
        finalPayable = netPosition.abs()
    } else if (netPosition > 0) {
        finalReceivable = netPosition
    }

    boolean isSettled = (netPosition == 0G)

    def lastTxn = transactions.sort { it.transactionDate }.last()

    return [
            party              : party,
            lastTransactionDate: lastTxn?.transactionDate,
            totalSales         : totalSales,
            totalPurchases     : totalPurchases,
            salesDue           : salesDue,
            purchaseDue        : purchaseDue,
            advanceGiven       : advanceGiven,
            advanceReceived    : advanceReceived,
            finalPayable       : finalPayable,
            finalReceivable    : finalReceivable,
            isSettled          : isSettled
    ]

}

Map getPartyLedger(Long partyId) {

    def party = partyRepository.findById(partyId)
            .orElseThrow { new RuntimeException("Party not found") }

    def transactions = transactionRepository.findByPartyId(partyId)
    def cashPayments = cashPaymentRepository.findByPartyIdAndPaymentDateBetween(
            partyId,
            LocalDate.of(2020,1,1),
            LocalDate.now()
    )

    def entries = []

    // -----------------------------
    // 1️⃣ Advance Cash Entries
    // -----------------------------
    cashPayments.each { payment ->

        BigDecimal debit = 0G
        BigDecimal credit = 0G

        if (payment.type.toString() == "PAID") {
            // We gave advance
            debit = payment.amount
        } else if (payment.type.toString() == "RECEIVED") {
            // Party gave advance
            credit = payment.amount
        }

        entries << [
                date       : payment.paymentDate,
                description: "Advance " + payment.type,
                debit      : debit,
                credit     : credit
        ]
    }

    // -----------------------------
    // 2️⃣ Transactions
    // -----------------------------
    transactions.each { txn ->

        BigDecimal debit = 0G
        BigDecimal credit = 0G

        if (txn.type == "PURCHASE") {
            credit = txn.amount
        } else if (txn.type == "SALE") {
            debit = txn.amount
        }

        entries << [
                date       : txn.transactionDate,
                description: txn.type + " - " + txn.product.name,
                debit      : debit,
                credit     : credit
        ]

        // -----------------------------
        // 3️⃣ Transaction Payments
        // -----------------------------

        txn.paymentHistory?.each { p ->

    BigDecimal pDebit = 0G
    BigDecimal pCredit = 0G

    boolean isAdvanceAdjustment =
            p.paymentMode == "ADVANCE" ||
            (p.remarks?.toLowerCase()?.contains("advance"))

    if (isAdvanceAdjustment) {

        // Advance was already recorded earlier
        // Now we are adjusting it

        if (txn.type == "PURCHASE") {
            // Reduce advance given → credit
            pCredit = p.amount
        } else if (txn.type == "SALE") {
            // Reduce advance received → debit
            pDebit = p.amount
        }

    } else {

        // Normal cash payment

        if (txn.type == "PURCHASE") {
            pDebit = p.amount
        } else if (txn.type == "SALE") {
            pCredit = p.amount
        }
    }

    entries << [
            date       : p.paymentDate,
            description: p.remarks ?: "Payment",
            debit      : pDebit,
            credit     : pCredit
    ]
}

    }

    // -----------------------------
    // 4️⃣ Sort by Date
    // -----------------------------
    entries = entries.sort { it.date }

    // -----------------------------
    // 5️⃣ Running Balance
    // -----------------------------
    BigDecimal balance = 0G

    entries.each { e ->
        balance += (e.debit ?: 0G)
        balance -= (e.credit ?: 0G)
        e.balance = balance
    }

    return [
            party  : party,
            entries: entries
    ]
}

void recalculatePartyBalance(Long partyId) {

    def party = partyRepository.findById(partyId)
            .orElseThrow { new RuntimeException("Party not found") }

    def transactions = transactionRepository.findByPartyId(party.id)

    BigDecimal purchaseDue = transactions
            .findAll { it.type == "PURCHASE" }
            .sum { it.dueAmount } ?: 0.0

    BigDecimal saleDue = transactions
            .findAll { it.type == "SALE" }
            .sum { it.dueAmount } ?: 0.0

    if (party.type == "SUPPLIER") {
        party.currentBalance = purchaseDue
    } else if (party.type == "BUYER") {
        party.currentBalance = saleDue
    } else {
        party.currentBalance = saleDue - purchaseDue
    }

    party.lastUpdated = new Date()
    partyRepository.save(party)
}

}