package com.trading.app.repository

import com.trading.app.entity.Income
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository
import java.time.LocalDate

@Repository
interface IncomeRepository extends JpaRepository<Income, Long> {

    List<Income> findAllByOrderByIncomeDateDesc()

    List<Income> findByIncomeDateBetween(LocalDate from, LocalDate to)

    List<Income> findByAccountId(Long accountId)

    long countByAccountId(Long accountId)

    @Query("SELECT COALESCE(SUM(i.amount), 0) FROM Income i WHERE i.account.id = :accountId")
    BigDecimal sumByAccountId(@Param("accountId") Long accountId)

    @Query("SELECT COALESCE(SUM(i.amount), 0) FROM Income i WHERE i.incomeDate BETWEEN :from AND :to")
    BigDecimal sumByDateRange(@Param("from") LocalDate from, @Param("to") LocalDate to)

    @Modifying
    @Query("UPDATE Income i SET i.closedAt = CURRENT_TIMESTAMP WHERE i.financialYear = :financialYear AND i.closedAt IS NULL")
    int closeFinancialYear(@Param("financialYear") String financialYear)

    // One row per (financial year, closed?) pair — lets FinancialYearService list closed and
    // closable years without loading every row. Tenant filter applies (JPQL).
    @Query("SELECT DISTINCT i.financialYear, CASE WHEN i.closedAt IS NULL THEN false ELSE true END FROM Income i WHERE i.financialYear IS NOT NULL")
    List<Object[]> findFinancialYearClosedFlags()
}
