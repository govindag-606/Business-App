package com.trading.app.repository

import com.trading.app.entity.ledger.JournalLine
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository

import java.time.LocalDate

@Repository
interface JournalLineRepository extends JpaRepository<JournalLine, Long> {

    // [source ref, text, signed amount, day] of everything that moved this account, without what was cancelled since.
    // The day is that of the record: the voucher of a corrected one carries the day of the correction.
    @Query("""
        SELECT je.sourceRef, je.narration, jl.debit - jl.credit, COALESCE((SELECT MIN(f.entryDate) FROM JournalEntry f WHERE f.sourceRef = je.sourceRef), je.entryDate)
          FROM JournalLine jl JOIN jl.journalEntry je
         WHERE jl.account.id = :accountId
           AND (je.sourceRef IS NULL OR (je.sourceRef NOT LIKE 'reverse:%' AND je.sourceRef NOT LIKE 'accountOpening:%'))
           AND NOT EXISTS (SELECT 1 FROM JournalEntry r WHERE r.sourceRef = CONCAT('reverse:entry:', CAST(je.id AS string)))
         ORDER BY je.entryDate, je.id
    """)
    List<Object[]> findLiveMoves(@Param("accountId") Long accountId)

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

    // [accountId, sum(debit - credit)] for every account with lines in the period: one query per
    // statement instead of one per account.
    @Query("""
        SELECT jl.account.id, SUM(jl.debit - jl.credit)
          FROM JournalLine jl
         WHERE jl.journalEntry.entryDate BETWEEN :from AND :to
         GROUP BY jl.account.id
    """)
    List<Object[]> sumSignedBalances(@Param("from") LocalDate from, @Param("to") LocalDate to)

    // Same, without year-end closing vouchers (sourceRef "fyClose:<FY>"), so a P&L for a closed
    // year still shows its real income and expenses instead of zero.
    @Query("""
        SELECT jl.account.id, SUM(jl.debit - jl.credit)
          FROM JournalLine jl
         WHERE jl.journalEntry.entryDate BETWEEN :from AND :to
           AND (jl.journalEntry.sourceRef IS NULL OR jl.journalEntry.sourceRef NOT LIKE 'fyClose:%')
         GROUP BY jl.account.id
    """)
    List<Object[]> sumSignedBalancesExcludingClosing(@Param("from") LocalDate from, @Param("to") LocalDate to)

    // Opening stock entered with a product ("openingStock:<productId>") is stock brought in, not a purchase.
    @Query("""
        SELECT COALESCE(SUM(jl.debit - jl.credit), 0)
          FROM JournalLine jl
         WHERE jl.account.id = :accountId
           AND jl.journalEntry.entryDate BETWEEN :from AND :to
           AND jl.journalEntry.sourceRef LIKE 'openingStock:%'
    """)
    BigDecimal sumOpeningStockEntered(@Param("accountId") Long accountId,
                                      @Param("from")      LocalDate from,
                                      @Param("to")        LocalDate to)

    // Loan EMIs, loan drawdowns and asset purchase/disposal exist only as vouchers; 'asset:%' does not match 'assetDep:'.
    // A corrected or deleted loan entry keeps its voucher next to a reversal; together they move nothing.
    @Query("""
        SELECT COALESCE(SUM(jl.debit - jl.credit), 0)
          FROM JournalLine jl
         WHERE jl.account.id = :accountId
           AND (jl.journalEntry.sourceRef LIKE 'loanRepay:%'
             OR jl.journalEntry.sourceRef LIKE 'loanReceive:%'
             OR jl.journalEntry.sourceRef LIKE 'asset:%'
             OR jl.journalEntry.sourceRef LIKE 'assetDispose:%')
           AND NOT EXISTS (SELECT 1 FROM JournalEntry r
                            WHERE r.sourceRef = CONCAT('reverse:entry:', CAST(jl.journalEntry.id AS string)))
    """)
    BigDecimal sumJournalOnlyMovements(@Param("accountId") Long accountId)

    // Same vouchers as above, counted: an account they touch is in use even when they net to zero.
    @Query("""
        SELECT COUNT(jl)
          FROM JournalLine jl
         WHERE jl.account.id = :accountId
           AND (jl.journalEntry.sourceRef LIKE 'loanRepay:%'
             OR jl.journalEntry.sourceRef LIKE 'loanReceive:%'
             OR jl.journalEntry.sourceRef LIKE 'asset:%'
             OR jl.journalEntry.sourceRef LIKE 'assetDispose:%')
           AND NOT EXISTS (SELECT 1 FROM JournalEntry r
                            WHERE r.sourceRef = CONCAT('reverse:entry:', CAST(jl.journalEntry.id AS string)))
    """)
    long countJournalOnlyMovements(@Param("accountId") Long accountId)

    // Debit total per voucher reference, e.g. the posted cost of every sale of one product.
    @Query("""
        SELECT je.sourceRef, je.entryDate, SUM(jl.debit)
          FROM JournalLine jl JOIN jl.journalEntry je
         WHERE je.sourceRef IN :refs
         GROUP BY je.sourceRef, je.entryDate
    """)
    List<Object[]> sumDebitsBySourceRef(@Param("refs") Collection<String> refs)

    // What one asset still carries in the books: purchase less the depreciation recorded for it.
    @Query("""
        SELECT COALESCE(SUM(jl.debit - jl.credit), 0)
          FROM JournalLine jl
         WHERE jl.account.id = :accountId
           AND (jl.journalEntry.sourceRef = :assetRef OR jl.journalEntry.sourceRef LIKE CONCAT(:depreciationPrefix, '%'))
    """)
    BigDecimal sumForAsset(@Param("accountId") Long accountId,
                           @Param("assetRef") String assetRef,
                           @Param("depreciationPrefix") String depreciationPrefix)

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
