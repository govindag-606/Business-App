package com.trading.app.repository

import com.trading.app.entity.Expense
import com.trading.app.entity.ExpenseCategory
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository
import java.time.LocalDate

@Repository
interface ExpenseRepository extends JpaRepository<Expense, Long> {

    /**
     * Get all expenses ordered by date (most recent first).
     */
    List<Expense> findAllByOrderByExpenseDateDesc()

    /**
     * Get expenses within a date range.
     */
    List<Expense> findByExpenseDateBetween(LocalDate from, LocalDate to)

    /**
     * Get expenses by category.
     */
    List<Expense> findByCategory(ExpenseCategory category)

    /**
     * Sum of all expenses within a date range.
     */
    @Query("SELECT COALESCE(SUM(e.amount), 0) FROM Expense e WHERE e.expenseDate BETWEEN :from AND :to")
    BigDecimal sumByDateRange(@Param("from") LocalDate from, @Param("to") LocalDate to)

    /**
     * Find all expenses using a specific account (for delete validations).
     */
    List<Expense> findByAccountId(Long accountId)

    /** Lightweight count for account-deactivation reference check. */
    long countByAccountId(Long accountId)

    @Query("SELECT e FROM Expense e WHERE LOWER(e.description) LIKE LOWER(CONCAT('%', :query, '%')) ESCAPE '\\' ORDER BY e.dateCreated DESC")
    List<Expense> searchByQuery(@Param("query") String query)

    @Modifying
    @Query("UPDATE Expense e SET e.closedAt = CURRENT_TIMESTAMP WHERE e.financialYear = :financialYear AND e.closedAt IS NULL")
    int closeFinancialYear(@Param("financialYear") String financialYear)

    // One row per (financial year, closed?) pair — lets FinancialYearService list closed and
    // closable years without loading every row. Tenant filter applies (JPQL).
    @Query("SELECT DISTINCT e.financialYear, CASE WHEN e.closedAt IS NULL THEN false ELSE true END FROM Expense e WHERE e.financialYear IS NOT NULL")
    List<Object[]> findFinancialYearClosedFlags()
}
