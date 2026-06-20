package com.trading.app.service

import com.trading.app.entity.CashPayment
import com.trading.app.entity.Party
import com.trading.app.entity.PaymentType
import com.trading.app.repository.CashPaymentRepository
import com.trading.app.repository.PartyRepository
import com.trading.app.repository.TransactionRepository
import com.trading.app.util.AdvanceBalanceCalculator
import com.trading.app.util.InputValidator
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
@Transactional
class CashPaymentService {

    @Autowired CashPaymentRepository    cashPaymentRepository
    @Autowired PartyRepository          partyRepository
    @Autowired TransactionRepository    transactionRepository
    @Autowired AdvanceBalanceCalculator advanceBalanceCalculator
    @Autowired InputValidator           inputValidator

    CashPayment createCashPayment(CashPayment payment) {
        def party = partyRepository.findById(payment.party.id)
            .orElseThrow { new RuntimeException("Party not found") }

        inputValidator.validateAmount(payment.amount)

        String txnType = (payment.type == PaymentType.RECEIVED) ? "PURCHASE" : "SALE"
        advanceBalanceCalculator.adjustAdvanceBalance(party, txnType, payment.amount, false)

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

        BigDecimal existingAdvance = 0.0
        if (transactionId) {
            def transaction = transactionRepository.findById(transactionId).orElse(null)
            existingAdvance = transaction?.paymentHistory
                ?.find { it.paymentMode == "ADVANCE" }?.amount ?: 0.0
        }

        return advanceBalanceCalculator.calculateAvailableAdvance(party, transactionType, dueAmount, existingAdvance)
    }

}
