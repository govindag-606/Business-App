package com.trading.app.service

import com.trading.app.entity.CashPayment
import com.trading.app.entity.Party
import com.trading.app.entity.PaymentType
import com.trading.app.repository.CashPaymentRepository
import com.trading.app.repository.PartyRepository
import com.trading.app.repository.TransactionRepository
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
@Transactional
class CashPaymentService {

    @Autowired CashPaymentRepository cashPaymentRepository
    @Autowired PartyRepository       partyRepository
    @Autowired TransactionRepository transactionRepository

    CashPayment createCashPayment(CashPayment payment) {
        def party = partyRepository.findById(payment.party.id)
            .orElseThrow { new RuntimeException("Party not found") }

        if (party.type == 'CASH_PARTY') {
            // No stock transactions involved — track running balance in currentBalance.
            // PAID (we give them money) → they owe us more → +
            // RECEIVED (they give us money) → they owe us less → -
            if (payment.type == PaymentType.PAID)     party.currentBalance += payment.amount
            if (payment.type == PaymentType.RECEIVED) party.currentBalance -= payment.amount
        } else {
            // Existing advance balance logic for SUPPLIER / BUYER / BOTH
            String txnType = (payment.type == PaymentType.RECEIVED) ? "SALE" : "PURCHASE"
            adjustAdvanceBalance(party, txnType, payment.amount, false)
        }

        party.lastUpdated = new Date()
        partyRepository.save(party)

        payment.party = party
        return cashPaymentRepository.save(payment)
    }

    List<CashPayment> getAllCashPayments() {
        cashPaymentRepository.findAllByOrderByPaymentDateDesc()
    }

    // Calculate how much advance is available for a transaction (for the UI).
    Map calculateAvailableAdvance(Long partyId, BigDecimal dueAmount,
                                  String transactionType, Long transactionId = null) {
        def party = partyRepository.findById(partyId)
            .orElseThrow { new RuntimeException("Party not found: $partyId") }

        BigDecimal advanceBalance = party.advanceBalance ?: 0.0

        if (transactionId) {
            // Edit mode: factor in the advance already used in this transaction
            def transaction = transactionRepository.findById(transactionId).orElse(null)
            BigDecimal existingAdvance = transaction?.paymentHistory
                ?.find { it.paymentMode == "ADVANCE" }?.amount ?: 0.0

            BigDecimal availableFromParty = 0.0
            if (transactionType == "SALE"     && advanceBalance > 0) availableFromParty = advanceBalance
            if (transactionType == "PURCHASE" && advanceBalance < 0) availableFromParty = advanceBalance.abs()

            BigDecimal totalUsable = availableFromParty + existingAdvance
            BigDecimal maxAllowed  = [totalUsable, dueAmount ?: 0.0].min()

            return [availableAdvance: totalUsable, maxAdvance: maxAllowed]
        }

        // New transaction mode
        BigDecimal usable = 0.0
        if (transactionType == "SALE"     && advanceBalance > 0) usable = advanceBalance
        if (transactionType == "PURCHASE" && advanceBalance < 0) usable = advanceBalance.abs()

        return [
            availableAdvance: usable,
            maxAdvance      : [usable, dueAmount ?: 0.0].min()
        ]
    }

    // Adjusts party.advanceBalance in memory (caller must save the party).
    // isUsage=true  → advance is being applied to a transaction (or reversed if isReversal=true)
    // isUsage=false → direct cash advance entry (CashPayment)
    void adjustAdvanceBalance(Party party, String transactionType, BigDecimal amount,
                              boolean isUsage, boolean isReversal = false) {
        if (!amount || amount <= 0) return

        if (isUsage) {
            if (!isReversal) {
                // Consuming advance
                if (transactionType == "PURCHASE") party.advanceBalance += amount
                else                               party.advanceBalance -= amount
            } else {
                // Reversing consumed advance
                if (transactionType == "PURCHASE") party.advanceBalance -= amount
                else                               party.advanceBalance += amount
            }
        } else {
            // Direct cash advance entry
            if (transactionType == "SALE")     party.advanceBalance += amount
            if (transactionType == "PURCHASE") party.advanceBalance -= amount
        }

        party.lastUpdated = new Date()
    }
}
