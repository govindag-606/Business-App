package com.trading.app.repository

import com.trading.app.entity.ledger.JournalLine
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository

import java.time.LocalDate

@Repository
interface JournalLineRepository extends JpaRepository<JournalLine, Long> {

    // Running balance for one account between dates: sum(debit - credit).
    // Caller interprets sign by Account.category (asset/expense natural Dr, others natural Cr).
    @Query("""
        SELECT COALESCE(SUM(jl.debit - jl.credit), 0)
          FROM JournalLine jl
         WHERE jl.account.id = :accountId
           AND jl.journalEntry.entryDate BETWEEN :from AND :to
    """)
    BigDecimal sumSignedBalance(@Param("accountId") Long accountId,
                                @Param("from")      LocalDate from,
                                @Param("to")        LocalDate to)

    // Same, without year-end closing vouchers (sourceRef "fyClose:<FY>"), so a P&L for a closed
    // year still shows its real income and expenses instead of zero.
    @Query("""
        SELECT COALESCE(SUM(jl.debit - jl.credit), 0)
          FROM JournalLine jl
         WHERE jl.account.id = :accountId
           AND jl.journalEntry.entryDate BETWEEN :from AND :to
           AND (jl.journalEntry.sourceRef IS NULL OR jl.journalEntry.sourceRef NOT LIKE 'fyClose:%')
    """)
    BigDecimal sumSignedBalanceExcludingClosing(@Param("accountId") Long accountId,
                                                @Param("from")      LocalDate from,
                                                @Param("to")        LocalDate to)

    // Loan EMIs, loan drawdowns and asset purchase/disposal exist only as vouchers; 'asset:%' does not match 'assetDep:'.
    @Query("""
        SELECT COALESCE(SUM(jl.debit - jl.credit), 0)
          FROM JournalLine jl
         WHERE jl.account.id = :accountId
           AND (jl.journalEntry.sourceRef LIKE 'loanRepay:%'
             OR jl.journalEntry.sourceRef LIKE 'loanReceive:%'
             OR jl.journalEntry.sourceRef LIKE 'asset:%'
             OR jl.journalEntry.sourceRef LIKE 'assetDispose:%')
    """)
    BigDecimal sumJournalOnlyMovements(@Param("accountId") Long accountId)

    // All lines for one account in a date range, newest first — used by Ledger page.
    @Query("""
        SELECT jl FROM JournalLine jl
         WHERE jl.account.id = :accountId
           AND jl.journalEntry.entryDate BETWEEN :from AND :to
         ORDER BY jl.journalEntry.entryDate DESC, jl.journalEntry.id DESC
    """)
    List<JournalLine> findForAccount(@Param("accountId") Long accountId,
                                     @Param("from")      LocalDate from,
                                     @Param("to")        LocalDate to)
}
