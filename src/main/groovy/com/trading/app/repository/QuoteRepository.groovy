package com.trading.app.repository

import com.trading.app.entity.Quote
import com.trading.app.entity.QuoteStatus
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository

import java.time.LocalDate

@Repository
interface QuoteRepository extends JpaRepository<Quote, Long> {

    /**
     * Find all quotes for a specific party.
     */
    List<Quote> findByPartyIdOrderByQuoteDateDesc(Long partyId)

    /**
     * Find all active quotes for a specific party.
     */
    List<Quote> findByPartyIdAndStatusOrderByQuoteDateDesc(Long partyId, QuoteStatus status)

    /**
     * Find all quotes for a specific product.
     */
    List<Quote> findByProductIdOrderByQuoteDateDesc(Long productId)

    /**
     * Find all quotes within a date range.
     */
    @Query("SELECT q FROM Quote q WHERE q.quoteDate BETWEEN :startDate AND :endDate ORDER BY q.quoteDate DESC")
    List<Quote> findByQuoteDateBetween(@Param("startDate") LocalDate startDate, @Param("endDate") LocalDate endDate)

    /**
     * Find all quotes that have expired.
     */
    @Query("SELECT q FROM Quote q WHERE q.validUntil < CURRENT_DATE AND q.status != com.trading.app.entity.QuoteStatus.CONVERTED")
    List<Quote> findExpiredQuotes()

    /**
     * Find all valid quotes for a party (not expired, active status).
     */
    @Query("SELECT q FROM Quote q WHERE q.party.id = :partyId AND q.validUntil >= CURRENT_DATE AND q.status = com.trading.app.entity.QuoteStatus.ACTIVE ORDER BY q.quoteDate DESC")
    List<Quote> findValidQuotesByPartyId(@Param("partyId") Long partyId)

    /**
     * Count quotes by status.
     */
    Long countByStatus(QuoteStatus status)

    /**
     * Find quote by transaction ID if it was converted.
     */
    List<Quote> findByConvertedTransactionId(Long transactionId)
}
