package com.trading.app.service
import com.trading.app.exception.AdvanceBalanceException
import com.trading.app.exception.ValidationException

import com.trading.app.entity.AdvanceRefund
import com.trading.app.entity.CashPayment
import com.trading.app.entity.Party
import com.trading.app.entity.PaymentType
import com.trading.app.entity.PaymentMode
import com.trading.app.repository.AccountRepository
import com.trading.app.repository.AdvanceRefundRepository
import com.trading.app.repository.PartyRepository
import com.trading.app.repository.CashPaymentRepository
import com.trading.app.util.AdvanceBalanceCalculator
import com.trading.app.util.InputValidator
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate

/**
 * Service for managing advance refunds.
 * Handles creation, validation, and tracking of refunds issued to parties.
 */
@Service
class AdvanceRefundService {

    private final AdvanceRefundRepository advanceRefundRepository
    private final PartyRepository partyRepository
    private final CashPaymentRepository cashPaymentRepository
    private final AccountRepository accountRepository
    private final AdvanceBalanceCalculator advanceBalanceCalculator
    private final InputValidator inputValidator

    AdvanceRefundService(AdvanceRefundRepository advanceRefundRepository, PartyRepository partyRepository, CashPaymentRepository cashPaymentRepository, AccountRepository accountRepository, AdvanceBalanceCalculator advanceBalanceCalculator, InputValidator inputValidator) {
        this.advanceRefundRepository = advanceRefundRepository
        this.partyRepository = partyRepository
        this.cashPaymentRepository = cashPaymentRepository
        this.accountRepository = accountRepository
        this.advanceBalanceCalculator = advanceBalanceCalculator
        this.inputValidator = inputValidator
    }

    /**
     * Create a refund for advance balance.
     * Validates refund amount, creates AdvanceRefund record, and records corresponding CashPayment.
     * All operations are atomic.
     *
     * @param partyId Party ID to refund to
     * @param amount Refund amount (must be positive)
     * @param reason Reason for refund (required)
     * @param accountId Cash/bank account from which the refund was paid out (REQUIRED).
     *                  A refund is a real cash outflow; without an account it would not
     *                  appear in /accounts totals and the cash balance would silently drift.
     * @param remarks Optional additional remarks
     * @return Created AdvanceRefund record
     * @throws RuntimeException if validation fails or party not found
     */
    @Transactional
    AdvanceRefund refundAdvance(Long partyId, BigDecimal amount, String reason,
                                Long accountId, String remarks = null) {
        // Validate inputs
        if (!partyId)
            throw new ValidationException("Party ID must be specified for refund")
        if (!amount || amount <= 0)
            throw new ValidationException("Refund amount must be greater than zero")
        if (!reason || reason.trim().isEmpty())
            throw new ValidationException("Refund reason cannot be empty")
        if (!accountId || accountId <= 0)
            throw new ValidationException(
                "Cash/Bank account is required for an advance refund — the refund moves real cash, " +
                "so it must be recorded against the account it came out of."
            )

        def party = partyRepository.findById(partyId)
            .orElseThrow { new AdvanceBalanceException("Party not found: $partyId") }

        // Validate refund is possible
        validateRefund(party, amount)

        // Create CashPayment record to track the refund
        // We issued refund (PAID) from our account
        def account = accountRepository.findById(accountId)
            .orElseThrow { new AdvanceBalanceException("Account not found: $accountId") }
        def cashPayment = new CashPayment(
            party       : party,
            type        : PaymentType.PAID,  // We paid out the refund
            amount      : amount,
            paymentMode : PaymentMode.CASH,
            description : "Advance Refund: $reason",
            paymentDate : LocalDate.now(),
            remarks     : remarks,
            account     : account
        )
        def savedPayment = cashPaymentRepository.save(cashPayment)

        // Create AdvanceRefund record
        def refund = new AdvanceRefund(
            party          : party,
            cashPayment    : savedPayment,
            refundDate     : LocalDate.now(),
            amount         : amount,
            reason         : reason,
            remarks        : remarks
        )

        def saved = advanceRefundRepository.save(refund)

        // Refund reduces advanceReceived (validateRefund guaranteed advanceReceived ≥ amount).
        advanceBalanceCalculator.refundReceived(party, amount)
        partyRepository.save(party)

        return saved
    }

    /**
     * Validate if a refund is possible for the given party and amount.
     * Refund is valid if party has sufficient advance balance.
     *
     * @param party Party object
     * @param amount Refund amount (must be positive)
     * @throws RuntimeException if refund validation fails
     */
    void validateRefund(Party party, BigDecimal amount) {
        if (!party)
            throw new ValidationException("Party cannot be null")
        if (!amount || amount <= 0)
            throw new ValidationException("Refund amount must be greater than zero")

        // Can only refund the portion the party paid us in advance (advanceReceived).
        // advanceGiven (cash we paid them) is not ours to refund.
        BigDecimal availableForRefund = party.advanceReceived ?: 0.0G

        if (amount > availableForRefund) {
            throw new ValidationException(
                "Cannot refund ₹${amount}: Party '${party.name}' has only ₹${availableForRefund} in received-advance. " +
                "advanceGiven (₹${party.advanceGiven ?: 0.0G}) is cash we paid the party — not refundable by us."
            )
        }
    }

    /**
     * Get refund history for a party.
     * Returns all refunds issued to the party in descending date order.
     *
     * @param partyId Party ID
     * @return List of AdvanceRefund records
     */
    @Transactional(readOnly = true)
    List<AdvanceRefund> getRefundHistory(Long partyId) {
        advanceRefundRepository.findByPartyIdOrderByRefundDateDesc(partyId)
    }

    /**
     * Get total refunds issued to a party within a date range.
     *
     * @param partyId Party ID
     * @param startDate Start date (inclusive)
     * @param endDate End date (inclusive)
     * @return Total refund amount
     */
    @Transactional(readOnly = true)
    BigDecimal getTotalRefundsForPeriod(Long partyId, LocalDate startDate, LocalDate endDate) {
        def refunds = advanceRefundRepository.findByPartyIdAndRefundDateBetween(partyId, startDate, endDate)
        refunds.sum { it.amount } ?: 0.0
    }

    /**
     * Get all refunds for all parties in a date range.
     *
     * @param startDate Start date (inclusive)
     * @param endDate End date (inclusive)
     * @return List of AdvanceRefund records
     */
    @Transactional(readOnly = true)
    List<AdvanceRefund> getRefundsForPeriod(LocalDate startDate, LocalDate endDate) {
        advanceRefundRepository.findByRefundDateBetweenOrderByRefundDateDesc(startDate, endDate)
    }

    /**
     * Get refund by ID.
     *
     * @param refundId Refund ID
     * @return AdvanceRefund record
     * @throws RuntimeException if not found
     */
    @Transactional(readOnly = true)
    AdvanceRefund getById(Long refundId) {
        advanceRefundRepository.findById(refundId)
            .orElseThrow { new AdvanceBalanceException("Refund not found: $refundId") }
    }
}
