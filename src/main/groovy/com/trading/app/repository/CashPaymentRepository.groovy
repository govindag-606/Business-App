package com.trading.app.repository

import com.trading.app.entity.CashPayment
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository
import java.time.LocalDate

@Repository
interface CashPaymentRepository extends JpaRepository<CashPayment, Long> {
    List<CashPayment> findByPartyId(Long partyId)
    List<CashPayment> findByPartyIdAndPaymentDateBetween(Long partyId, LocalDate startDate, LocalDate endDate)
    List<CashPayment> findByType(String type)
    List<CashPayment> findByPaymentDateBetween(LocalDate startDate, LocalDate endDate)

    @Query("SELECT p FROM CashPayment p LEFT JOIN FETCH p.party LEFT JOIN FETCH p.account ORDER BY p.paymentDate DESC")
    List<CashPayment> findAllByOrderByPaymentDateDesc()

    @Query("SELECT p FROM CashPayment p LEFT JOIN FETCH p.account WHERE p.party.id = :partyId ORDER BY p.paymentDate DESC")
    List<CashPayment> findByPartyIdWithAccounts(@Param("partyId") Long partyId)
}
