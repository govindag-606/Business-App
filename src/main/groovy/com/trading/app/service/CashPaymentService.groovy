package com.trading.app.service

import com.trading.app.entity.CashPayment
import com.trading.app.entity.Party
import com.trading.app.entity.PaymentType
import com.trading.app.entity.PaymentMode
import com.trading.app.repository.CashPaymentRepository
import com.trading.app.repository.PartyRepository
import com.trading.app.repository.TransactionRepository
import com.trading.app.util.AdvanceBalanceCalculator
import com.trading.app.util.InputValidator
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class CashPaymentService {

    @Autowired CashPaymentRepository    cashPaymentRepository
    @Autowired PartyRepository          partyRepository
    @Autowired TransactionRepository    transactionRepository
    @Autowired AdvanceBalanceCalculator advanceBalanceCalculator
    @Autowired InputValidator           inputValidator

    /**
     * Record a cash payment or opening balance entry.
     * Updates party's advance balance atomically with payment creation.
     * Opening balance entries do not affect accounts (account field remains null).
     */
    @Transactional
    CashPayment createCashPayment(CashPayment payment) {
        def party = partyRepository.findById(payment.party.id)
            .orElseThrow { new RuntimeException("Party not found") }

        inputValidator.validateAmount(payment.amount)

        /*
        OPENING BALANCE HANDLING:
        ────────────────────────
        Opening balances (historical dues from before app usage) are stored as CashPayment entities
        with paymentMode="OPENING" to maintain audit trail, but they:
        • Do NOT affect bank/cash accounts (account field is NULL)
        • DO affect party balance (stored in advanceBalance)
        • Are IMMUTABLE after creation
        • Help track historical positions without transaction records

        PAYMENT TYPE TO TXN TYPE MAPPING:
        ────────────────────────────────
        PaymentType.RECEIVED → "PURCHASE" context
          e.g., we received ₹1000 from a supplier (they gave us advance)
          → advanceBalance += 1000 (we have credit with them)

        PaymentType.PAID → "SALE" context
          e.g., we paid ₹500 to a buyer (we gave them advance)
          → advanceBalance -= 500 (we owe them goods)
        */

        // Check advance limits before accepting advance payment (skip for opening balance)
        if (payment.type == PaymentType.RECEIVED && payment.paymentMode != PaymentMode.OPENING &&
            !party.canAcceptMoreAdvance(payment.amount)) {
            throw new RuntimeException(
                "Cannot accept advance: Would exceed advance limit of ₹${party.advanceLimit}. " +
                "Current advance: ₹${party.advanceBalance > 0 ? party.advanceBalance : 0}. " +
                "Available headroom: ₹${party.advanceHeadroom}"
            )
        }

        String txnType = (payment.type == PaymentType.RECEIVED) ? "PURCHASE" : "SALE"
        advanceBalanceCalculator.adjustAdvanceBalance(party, txnType, payment.amount, false)

        partyRepository.save(party)

        payment.party = party
        return cashPaymentRepository.save(payment)
    }

    @Transactional(readOnly = true)
    List<CashPayment> getAllCashPayments() {
        def payments = cashPaymentRepository.findAllByOrderByPaymentDateDesc()
        // Force-load LAZY @ManyToOne associations — templates (cash-payments.html)
        // render payment.party.name; OSIV is off so post-return access would fail.
        payments.each { p ->
            p.party?.name
            p.account?.name
        }
        return payments
    }

    /**
     * Calculate how much advance is available for a transaction (for the UI).
     *
     * ADVANCE LOGIC EXPLANATION (THE CONFUSING INVERSION):
     * ────────────────────────────────────────────────────
     *
     * advanceBalance stores both opening balance AND live advances using a sign convention:
     *
     *   POSITIVE (+) = We received advance/credit
     *     • Supplier gave us advance (we can use on PURCHASE)
     *     • Opening balance where supplier owes us
     *
     *   NEGATIVE (-) = We gave advance/credit
     *     • We gave supplier advance (they can use on PURCHASE)
     *     • Opening balance where we owe supplier
     *
     * WHY IT'S INVERTED (KEY INSIGHT):
     * ────────────────────────────────
     *
     * For PURCHASE (buying from supplier):
     *   IF advanceBalance < 0 → We previously gave them advance
     *     → They have credit with us
     *     → They can use it (usable = abs(advanceBalance))
     *   IF advanceBalance > 0 → Supplier gave us advance
     *     → We can't use advance on purchase (wrong direction)
     *
     * For SALE (selling to buyer):
     *   IF advanceBalance > 0 → We received advance from buyer
     *     → We have credit to apply to their sale
     *     → They can use it (usable = advanceBalance)
     *   IF advanceBalance < 0 → We gave buyer advance
     *     → They don't need advance on sale (wrong direction)
     *
     * USAGE IN UI:
     * ───────────
     * • New transaction: uses current party.advanceBalance
     * • Edit transaction: includes advance already applied to this transaction
     *   (prevents double-counting when user adjusts advance field)
     */
    @Transactional(readOnly = true)
    Map calculateAvailableAdvance(Long partyId, BigDecimal dueAmount,
                                  String transactionType, Long transactionId = null) {
        def party = partyRepository.findById(partyId)
            .orElseThrow { new RuntimeException("Party not found: $partyId") }

        BigDecimal existingAdvance = 0.0
        if (transactionId) {
            def transaction = transactionRepository.findById(transactionId).orElse(null)
            // Touch the LAZY paymentHistory inside the tx; this method runs read-only
            // but the lookup below would fail with no session if @Transactional is missing.
            existingAdvance = transaction?.paymentHistory
                ?.find { it.paymentMode == "ADVANCE" }?.amount ?: 0.0
        }

        return advanceBalanceCalculator.calculateAvailableAdvance(party, transactionType, dueAmount, existingAdvance)
    }

}
