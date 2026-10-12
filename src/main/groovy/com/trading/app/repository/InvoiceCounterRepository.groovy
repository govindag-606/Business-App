package com.trading.app.repository

import com.trading.app.entity.ledger.InvoiceCounter
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface InvoiceCounterRepository extends JpaRepository<InvoiceCounter, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT c FROM InvoiceCounter c WHERE c.financialYear = :fy")
    Optional<InvoiceCounter> findByFinancialYearForUpdate(@Param("fy") String fy)

    Optional<InvoiceCounter> findByFinancialYear(String financialYear)
}
