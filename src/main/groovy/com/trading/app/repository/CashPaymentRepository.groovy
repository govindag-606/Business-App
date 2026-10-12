package com.trading.app.repository

import com.trading.app.entity.ledger.CashPayment
import com.trading.app.entity.ledger.PaymentType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository
import java.time.LocalDate

@Repository
interface CashPaymentRepository extends JpaRepository<CashPayment, Long> {
    List<CashPayment> findByPartyId(Long partyId)
    List<CashPayment> findByPartyIdAndPaymentDateBetween(Long partyId, LocalDate startDate, LocalDate endDate)
    List<CashPayment> findByType(PaymentType type)
    List<CashPayment> findByPaymentDateBetween(LocalDate startDate, LocalDate endDate)

    /**
     * Find all cash payments ordered by date (most recent first), with eager-loaded relationships.
     */
    @Query("SELECT p FROM CashPayment p LEFT JOIN FETCH p.party LEFT JOIN FETCH p.account ORDER BY p.paymentDate DESC")
    List<CashPayment> findAllByOrderByPaymentDateDesc()

    /**
     * Find cash payments for a party with accounts eager-loaded.
     */
    @Query("SELECT p FROM CashPayment p LEFT JOIN FETCH p.account WHERE p.party.id = :partyId ORDER BY p.paymentDate DESC")
    List<CashPayment> findByPartyIdWithAccounts(@Param("partyId") Long partyId)

    /**
     * Find all cash payments using a specific account (for delete validations).
     */
    List<CashPayment> findByAccountId(Long accountId)

    /** Lightweight count for account-deactivation reference check. */
    long countByAccountId(Long accountId)
}
