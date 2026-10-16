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
        if (payment.account?.type == com.trading.app.entity.account.AccountType.LIABILITY)
            throw new com.trading.app.exception.ValidationException(
                "Cash payments cannot be booked against a LIABILITY account ('${payment.account.accountHolderName}'). " +
                "Repay loans via 'Transfer between my accounts' instead.")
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

        // Per-party max-transaction sanity cap (prevents ₹10 Cr / ₹10 L typos). 0 = no cap.
        // Skip for opening balance mirror (that's a historical figure, not a new entry).
        if (payment.paymentMode != PaymentMode.OPENING &&
            !party.isWithinMaxTransactionAmount(payment.amount)) {
            throw new ValidationException(
                "Payment of ₹${payment.amount} exceeds the per-party cap for " +
                "'${party.name}' (₹${party.maxTransactionAmount}). " +
                "Raise the party's cap on the party edit page if this is intentional."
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
            p.account?.accountHolderName
        }
        return payments.collect { new CashPaymentDTO(it) }
    }

    /**
     * Calculate how much advance is available for a transaction (for the UI).
     * SALE consumes party.advanceReceived; PURCHASE consumes party.advanceGiven.
     * See AdvanceBalanceCalculator and glossary#inv-usable-adv.
     * The edit path passes transactionId so the already-applied ADVANCE row is excluded
     * from the available pool (prevents double-counting while the user tweaks the field).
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
