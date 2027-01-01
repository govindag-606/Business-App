package com.trading.app.repository

import com.trading.app.entity.ledger.JournalEntry
import com.trading.app.entity.ledger.VoucherType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository

import java.time.LocalDate

@Repository
interface JournalEntryRepository extends JpaRepository<JournalEntry, Long> {

    // Lines and accounts come along: every reader walks them (open-in-view is off).
    @Query("""
        SELECT DISTINCT je FROM JournalEntry je
          LEFT JOIN FETCH je.lines jl
          LEFT JOIN FETCH jl.account
         WHERE je.entryDate BETWEEN :from AND :to
         ORDER BY je.entryDate DESC, je.id DESC
    """)
    List<JournalEntry> findWithLinesBetween(@Param("from") LocalDate from, @Param("to") LocalDate to)

    List<JournalEntry> findByFinancialYearOrderByEntryDateDescIdDesc(String fy)

    List<JournalEntry> findBySourceRef(String sourceRef)

    @Query("SELECT DISTINCT e FROM JournalEntry e JOIN FETCH e.lines WHERE e.sourceRef IN :refs")
    List<JournalEntry> findWithLinesBySourceRefIn(@Param("refs") Collection<String> refs)

    List<JournalEntry> findBySourceRefStartingWith(String prefix)

    // Loan money received and repaid, newest first, without what was corrected or deleted since.
    @Query("""
        SELECT DISTINCT e FROM JournalEntry e
          LEFT JOIN FETCH e.lines l
          LEFT JOIN FETCH l.account
         WHERE (e.sourceRef LIKE 'loanReceive:%' OR e.sourceRef LIKE 'loanRepay:%')
           AND NOT EXISTS (SELECT 1 FROM JournalEntry r WHERE r.sourceRef = CONCAT('reverse:entry:', CAST(e.id AS string)))
         ORDER BY e.entryDate DESC, e.id DESC
    """)
    List<JournalEntry> findLiveLoanEntries()

    // One row per (calendar year, month, closed?): the date, because receipts, transfers and assets leave financialYear empty.
    // Years closed before vouchers were stamped are known by their closing voucher, the only ones whose reference starts with "fy".
    @Query("SELECT DISTINCT YEAR(e.entryDate), MONTH(e.entryDate), CASE WHEN e.closedAt IS NOT NULL OR e.sourceRef LIKE 'fy%' THEN true ELSE false END FROM JournalEntry e")
    List<Object[]> findMonthClosedFlags()

    @Modifying
    @Query("UPDATE JournalEntry e SET e.closedAt = CURRENT_TIMESTAMP WHERE e.entryDate BETWEEN :from AND :to AND e.closedAt IS NULL")
    int closeBetween(@Param("from") LocalDate from, @Param("to") LocalDate to)

    @Query("SELECT MAX(je.id) FROM JournalEntry je WHERE je.voucherType = :type AND je.financialYear = :fy")
    Long findMaxIdByVoucherTypeAndFy(@Param("type") VoucherType type, @Param("fy") String fy)
}
