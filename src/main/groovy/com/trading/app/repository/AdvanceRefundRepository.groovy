package com.trading.app.repository

import com.trading.app.entity.AdvanceRefund
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository
import java.time.LocalDate

@Repository
interface AdvanceRefundRepository extends JpaRepository<AdvanceRefund, Long> {

    /**
     * Find all refunds for a party, ordered by date descending (most recent first).
     */
    List<AdvanceRefund> findByPartyIdOrderByRefundDateDesc(Long partyId)

    /**
     * Find refunds for a party within a date range.
     */
    List<AdvanceRefund> findByPartyIdAndRefundDateBetween(Long partyId, LocalDate startDate, LocalDate endDate)

    /**
     * Find all refunds within a date range, ordered by date descending.
     */
    List<AdvanceRefund> findByRefundDateBetweenOrderByRefundDateDesc(LocalDate startDate, LocalDate endDate)

    /**
     * Find refunds by cash payment ID (to track refund source).
     */
    List<AdvanceRefund> findByCashPaymentId(Long cashPaymentId)

    /**
     * Count total refunds for a party.
     */
    Long countByPartyId(Long partyId)

    /**
     * Find refunds with eager-loaded relationships.
     */
    @Query("SELECT r FROM AdvanceRefund r LEFT JOIN FETCH r.party LEFT JOIN FETCH r.cashPayment ORDER BY r.refundDate DESC")
    List<AdvanceRefund> findAllWithPartyAndPayment()
}
