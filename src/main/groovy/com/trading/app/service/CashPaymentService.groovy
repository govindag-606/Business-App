package com.trading.app.service
import groovy.transform.PackageScope
import com.trading.app.exception.InvalidTransactionException

import com.trading.app.exception.ValidationException
import com.trading.app.entity.ledger.CashPayment
import com.trading.app.entity.party.Party
import com.trading.app.entity.ledger.PaymentType
import com.trading.app.entity.ledger.PaymentMode
import com.trading.app.dto.CashPaymentDTO
import com.trading.app.repository.CashPaymentRepository
import com.trading.app.repository.PartyRepository
import com.trading.app.repository.TransactionRepository
import com.trading.app.security.TenantContext
import com.trading.app.service.AdvanceBalanceCalculator
import com.trading.app.util.InputValidator
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class CashPaymentService {

    @PackageScope final CashPaymentRepository cashPaymentRepository
    @PackageScope final PartyRepository partyRepository
    @PackageScope final TransactionRepository transactionRepository
    @PackageScope final AdvanceBalanceCalculator advanceBalanceCalculator
    @PackageScope final InputValidator inputValidator

    CashPaymentService(CashPaymentRepository cashPaymentRepository, PartyRepository partyRepository, TransactionRepository transactionRepository, AdvanceBalanceCalculator advanceBalanceCalculator, InputValidator inputValidator) {
        this.cashPaymentRepository = cashPaymentRepository
        this.partyRepository = partyRepository
        this.transactionRepository = transactionRepository
        this.advanceBalanceCalculator = advanceBalanceCalculator
        this.inputValidator = inputValidator
    }

    /**
     * Record a cash payment or opening balance entry.
     * IMPORTANT: This method creates the payment record ONLY.
     * It does NOT mutate party state — that is handled by PartyService.
     * This breaks the circular dependency between services.
     *
     * Caller (PartyService) is responsible for:
     * • Validating advance limits
     * • Mutating party.advanceBalance
     * • Saving the party
     */
    @Transactional
    CashPayment createCashPayment(CashPayment payment) {
        // Set tenant ID from current security context
        Long currentUserId = TenantContext.getUserId()
        if (currentUserId == null || currentUserId == -1L) {
            throw new IllegalStateException("No tenant context available for cash payment creation")
        }
        payment.ownerUserId = currentUserId
        inputValidator.validateAmount(payment.amount)
        inputValidator.validateDescription(payment.description, "Description")
        return cashPaymentRepository.save(payment)
    }

    /**
     * Record a cash payment with advance balance mutation.
     * Used internally by PartyService when creating opening balance.
     * Party mutation is handled atomically by caller within its transaction.
     */
    @Transactional
    CashPayment createCashPaymentWithAdvanceUpdate(CashPayment payment, Party party) {
        // Set tenant ID from current security context
        Long currentUserId = TenantContext.getUserId()
        if (currentUserId == null || currentUserId == -1L) {
            throw new IllegalStateException("No tenant context available for cash payment creation")
        }
        payment.ownerUserId = currentUserId
        inputValidator.validateAmount(payment.amount)

        // Check advance limits before accepting advance payment (skip for opening balance)
        if (payment.type == PaymentType.RECEIVED && payment.paymentMode != PaymentMode.OPENING &&
            !party.canAcceptMoreAdvance(payment.amount)) {
            throw new ValidationException(
                "Cannot accept advance: Would exceed advance limit of ₹${party.advanceLimit}. " +
                "Current advance: ₹${party.advanceBalance > 0 ? party.advanceBalance : 0}. " +
                "Available headroom: ₹${party.advanceHeadroom}"
            )
        }

        if (payment.type == PaymentType.RECEIVED) {
            advanceBalanceCalculator.recordReceived(party, payment.amount)
        } else if ((party.advanceReceived ?: 0.0G) > 0) {
            // PAID payment with outstanding received advance → repayment, not new advance given
            advanceBalanceCalculator.refundReceived(party, payment.amount)
        } else {
            advanceBalanceCalculator.recordGiven(party, payment.amount)
        }

        // Persist the updated party balance
        partyRepository.save(party)

        payment.party = party
        return cashPaymentRepository.save(payment)
    }

    @Transactional(readOnly = true)
    List<CashPaymentDTO> getAllCashPayments() {
        def payments = cashPaymentRepository.findAllByOrderByPaymentDateDesc()
        // Force-load LAZY @ManyToOne associations — templates (cash-payments.html)
        // render payment.party.name; OSIV is off so post-return access would fail.
        payments.each { p ->
            p.party?.name
            p.account?.name
        }
        return payments.collect { new CashPaymentDTO(it) }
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
            .orElseThrow { new InvalidTransactionException("Party not found: $partyId") }

        BigDecimal existingAdvance = 0.0
        if (transactionId) {
            def transaction = transactionRepository.findById(transactionId).orElse(null)
            // Touch the LAZY paymentHistory inside the tx; this method runs read-only
            // but the lookup below would fail with no session if @Transactional is missing.
            existingAdvance = transaction?.paymentHistory
                ?.find { it.paymentMode == PaymentMode.ADVANCE }?.amount ?: 0.0
        }

        return advanceBalanceCalculator.calculateAvailableAdvance(party, transactionType, dueAmount, existingAdvance)
    }

}
