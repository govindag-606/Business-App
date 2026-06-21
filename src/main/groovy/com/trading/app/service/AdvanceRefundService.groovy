package com.trading.app.service

import com.trading.app.entity.AdvanceRefund
import com.trading.app.entity.CashPayment
import com.trading.app.entity.Party
import com.trading.app.entity.PaymentType
import com.trading.app.entity.PaymentMode
import com.trading.app.repository.AdvanceRefundRepository
import com.trading.app.repository.PartyRepository
import com.trading.app.repository.CashPaymentRepository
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

    @Autowired AdvanceRefundRepository  advanceRefundRepository
    @Autowired PartyRepository           partyRepository
    @Autowired CashPaymentRepository     cashPaymentRepository
    @Autowired InputValidator            inputValidator

    /**
     * Create a refund for advance balance.
     * Validates refund amount, creates AdvanceRefund record, and records corresponding CashPayment.
     * All operations are atomic.
     *
     * @param partyId Party ID to refund to
     * @param amount Refund amount (must be positive)
     * @param reason Reason for refund (required)
     * @param remarks Optional additional remarks
     * @param accountId Optional account from which refund was issued (nullable)
     * @return Created AdvanceRefund record
     * @throws RuntimeException if validation fails or party not found
     */
    @Transactional
    AdvanceRefund refundAdvance(Long partyId, BigDecimal amount, String reason,
                                String remarks = null, Long accountId = null) {
        // Validate inputs
        if (!partyId)
            throw new RuntimeException("Party ID must be specified for refund")
        if (!amount || amount <= 0)
            throw new RuntimeException("Refund amount must be greater than zero")
        if (!reason || reason.trim().isEmpty())
            throw new RuntimeException("Refund reason cannot be empty")

        def party = partyRepository.findById(partyId)
            .orElseThrow { new RuntimeException("Party not found: $partyId") }

        // Validate refund is possible
        validateRefund(party, amount)

        // Create CashPayment record to track the refund
        // We issued refund (PAID) from our account
        def cashPayment = new CashPayment(
            party       : party,
            type        : PaymentType.PAID,  // We paid out the refund
            amount      : amount,
            paymentMode : PaymentMode.CASH,
            description : "Advance Refund: $reason",
            paymentDate : LocalDate.now(),
            remarks     : remarks,
            account     : null  // accountId can be loaded by caller if needed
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

        // Update party's advance balance (refund reduces it)
        // If advance is positive (we received advance), it decreases
        // If advance is negative (we gave advance), it becomes less negative
        party.advanceBalance = (party.advanceBalance ?: 0.0) - amount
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
            throw new RuntimeException("Party cannot be null")
        if (!amount || amount <= 0)
            throw new RuntimeException("Refund amount must be greater than zero")

        // Can only refund if there's a positive advance balance (we received advance)
        // Negative advance (we gave advance) cannot be refunded by us
        BigDecimal availableForRefund = (party.advanceBalance > 0) ? party.advanceBalance : 0.0

        if (amount > availableForRefund) {
            throw new RuntimeException(
                "Cannot refund ₹${amount}: Party '${party.name}' has only ₹${availableForRefund} in available advance. " +
                "Current advance balance: ₹${party.advanceBalance ?: 0.0}"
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
            .orElseThrow { new RuntimeException("Refund not found: $refundId") }
    }
}
