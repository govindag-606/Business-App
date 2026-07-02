package com.trading.app.saga

import com.trading.app.entity.Party
import com.trading.app.exception.ValidationException
import com.trading.app.repository.PartyRepository
import com.trading.app.service.AdvanceRefundService
import com.trading.app.service.PartyBalanceService
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal

/**
 * Saga: Advance Refund Workflow
 *
 * Steps:
 * 1. Validate refund amount <= advanceReceived
 * 2. Create refund record (durable)
 * 3. Update party.advanceReceived
 * 4. Recalculate party balance
 * 5. If step 3 fails, rollback step 2 (compensating transaction)
 *
 * Ensures advance refund is atomic across multiple services.
 */
@Component
class AdvanceRefundSaga {
    private static final Logger log = LoggerFactory.getLogger(AdvanceRefundSaga)

    @Autowired PartyRepository partyRepository
    @Autowired AdvanceRefundService advanceRefundService
    @Autowired PartyBalanceService partyBalanceService

    @Transactional
    void refundAdvance(Long partyId, BigDecimal refundAmount, String remarks) {
        log.info("Starting advance refund saga: partyId={}, amount={}", partyId, refundAmount)

        // Step 1: Validate refund amount
        def party = partyRepository.findById(partyId)
            .orElseThrow { new ValidationException("Party not found: $partyId") }

        if (refundAmount <= 0) {
            throw new ValidationException("Refund amount must be > 0")
        }

        if (refundAmount > party.advanceReceived) {
            throw new ValidationException(
                "Cannot refund ₹${refundAmount}. Advance received is only ₹${party.advanceReceived}")
        }

        try {
            // Step 2: Create refund record (durable point)
            log.info("Creating refund record: partyId={}, amount={}", partyId, refundAmount)
            def refundRecord = advanceRefundService.createRefund(partyId, refundAmount, remarks)

            // Step 3: Update party.advanceReceived
            log.info("Updating party advance: partyId={}, oldAdvance={}", partyId, party.advanceReceived)
            party.advanceReceived -= refundAmount
            partyRepository.save(party)

            // Step 4: Recalculate balance
            log.info("Recalculating balance: partyId={}", partyId)
            partyBalanceService.recalculateBalance(partyId)

            log.info("Advance refund saga completed: partyId={}, refundId={}", partyId, refundRecord.id)
        } catch (Exception e) {
            // Compensating transaction: mark refund as failed
            log.error("Advance refund saga failed: partyId={}, error={}", partyId, e.message)
            advanceRefundService.markAsFailedIfExists(partyId, refundAmount)
            throw e
        }
    }
}
