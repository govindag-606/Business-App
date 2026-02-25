package com.trading.app.service

import com.trading.app.entity.CashPayment
import com.trading.app.entity.Party
import com.trading.app.entity.PaymentType
import com.trading.app.repository.CashPaymentRepository
import com.trading.app.repository.PartyRepository
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
@Transactional
class CashPaymentService {

    @Autowired CashPaymentRepository cashPaymentRepository
    @Autowired PartyRepository partyRepository

    @Transactional
    CashPayment createCashPayment(CashPayment payment) {
        // Fetch managed Party
        def party = partyRepository.findById(payment.party.id)
                .orElseThrow { new RuntimeException("Party not found") }

        // Update advance balance (NOT regular balance)
//        if (payment.type == PaymentType.RECEIVED) {
//            party.advanceBalance += payment.amount  // Customer paid us advance
//        } else {
//            party.advanceBalance -= payment.amount  // We paid supplier advance
//        }

        String txnType = (payment.type == PaymentType.RECEIVED) ? "SALE" : "PURCHASE"
        adjustAdvanceBalance(party, txnType, payment.amount, false)

        party.lastUpdated = new Date()
        partyRepository.save(party)

        // Assign managed Party back
        payment.party = party
        cashPaymentRepository.save(payment)
    }

    List<CashPayment> getAllCashPayments() {
        cashPaymentRepository.findAllByOrderByPaymentDateDesc()
    }

Map calculateAvailableAdvance(Long partyId,
                              BigDecimal dueAmount,
                              String transactionType, Long TransactionId = null) {

    def party = partyRepository.findById(partyId)
            .orElseThrow { new RuntimeException("Party not found with id: $partyId") }

    BigDecimal totalAdvance = party.advanceBalance ?: 0.0

    // If editing transaction, add back its advance usage
    if (transactionId) {

        def transaction = transactionRepository.findById(transactionId).orElse(null)

        if (transaction) {
            def existingAdvance = transaction.paymentHistory
                    ?.find { it.paymentMode == "ADVANCE" }
                    ?.amount ?: 0.0

            if (transactionType == "SALE") {
                totalAdvance += existingAdvance
            } else if (transactionType == "PURCHASE") {
                totalAdvance -= existingAdvance
            }
        }
    }

    BigDecimal advanceBalance = party.advanceBalance ?: 0.0

    BigDecimal usableAdvance = 0.0
    String displayText = ""
    BigDecimal rawAdvanceBalance = advanceBalance

    if (transactionType == "SALE") {

        // Only positive advance can be used
        if (totalAdvance > 0) {
            usableAdvance = totalAdvance
            displayText = "They paid advance: ₹"
        }

    } else if (transactionType == "PURCHASE") {

        // Only negative advance can be used
        if (totalAdvance < 0) {
            usableAdvance = Math.abs(totalAdvance)
            displayText = "We paid advance: ₹"
        }
    }

    BigDecimal maxAdvance = Math.min(usableAdvance, dueAmount ?: 0.0)

    return [
            availableAdvance : usableAdvance,
            maxAdvance       : maxAdvance,
            displayText      : displayText
    ]
}

void adjustAdvanceBalance(Party party,
                          String transactionType,
                          BigDecimal amount,
                          boolean isUsage,
                          boolean isReversal = false) {

    if (amount <= 0) return

    if (isUsage) {

        if (!isReversal) {
            // USING advance
            if (transactionType == "PURCHASE") {
                party.advanceBalance += amount
            } else if (transactionType == "SALE") {
                party.advanceBalance -= amount
            }
        } else {
            // REVERSING usage
            if (transactionType == "PURCHASE") {
                party.advanceBalance -= amount
            } else if (transactionType == "SALE") {
                party.advanceBalance += amount
            }
        }

    } else {
        // Direct advance entry
        if (transactionType == "SALE") {
            party.advanceBalance += amount
        } else if (transactionType == "PURCHASE") {
            party.advanceBalance -= amount
        }
    }

    party.lastUpdated = new Date()
}



}