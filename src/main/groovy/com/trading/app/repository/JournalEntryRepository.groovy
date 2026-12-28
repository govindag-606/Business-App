package com.trading.app.repository

import com.trading.app.entity.ledger.JournalEntry
import com.trading.app.entity.ledger.VoucherType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository

import java.time.LocalDate

@Repository
interface JournalEntryRepository extends JpaRepository<JournalEntry, Long> {

    List<JournalEntry> findByEntryDateBetweenOrderByEntryDateDescIdDesc(LocalDate from, LocalDate to)

    List<JournalEntry> findByFinancialYearOrderByEntryDateDescIdDesc(String fy)

    List<JournalEntry> findBySourceRef(String sourceRef)

    List<JournalEntry> findBySourceRefStartingWith(String prefix)

    @Query("SELECT MAX(je.id) FROM JournalEntry je WHERE je.voucherType = :type AND je.financialYear = :fy")
    Long findMaxIdByVoucherTypeAndFy(@Param("type") VoucherType type, @Param("fy") String fy)
}
