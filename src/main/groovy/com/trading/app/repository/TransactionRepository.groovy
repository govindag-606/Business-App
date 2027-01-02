package com.trading.app.repository

import com.trading.app.entity.ledger.Transaction
import com.trading.app.entity.ledger.TransactionType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository
import java.time.LocalDate
import java.time.LocalDateTime
import jakarta.persistence.LockModeType

@Repository
interface TransactionRepository extends JpaRepository<Transaction, Long> {
    /** Cancelled bills are left out: they keep their quantity for the record but moved nothing. */
    List<Transaction> findByCancelledAtIsNullAndTransactionDateBetween(LocalDateTime startDate, LocalDateTime endDate)
    List<Transaction> findByPartyIdAndTransactionDateBetween(Long partyId, LocalDateTime startDate, LocalDateTime endDate)
    List<Transaction> findByTypeAndTransactionDateBetween(TransactionType type, LocalDateTime startDate, LocalDateTime endDate)
    List<Transaction> findByPartyId(Long partyId)

    @Query("SELECT t FROM Transaction t WHERE t.amount = :amount AND CAST(t.transactionDate AS DATE) = :date")
    List<Transaction> findByAmountAndDate(@Param("amount") BigDecimal amount, @Param("date") LocalDate date)

    // Make sure this method exists
    List<Transaction> findAllByOrderByTransactionDateDesc()

    /** id, date, type, quantity, rate, discount, invoice number, financial year, entered at, year closed at, FY sequence: plain values, since every save of the product reads them all. */
    @Query("SELECT t.id, t.transactionDate, t.type, t.quantity, t.rate, t.discountAmount, t.invoiceNumber, t.financialYear, t.dateCreated, t.closedAt, t.fySequence FROM Transaction t WHERE t.product.id = :productId AND t.cancelledAt IS NULL")
    List<Object[]> findStockMoves(@Param("productId") Long productId)
    List<Transaction> findByProductIdAndTransactionDateBetween(Long productId, LocalDateTime startDate, LocalDateTime endDate)

    List<Transaction> findByPartyIdAndType(Long partyId, TransactionType type)
    List<Transaction> findByProductId(Long productId)

    // Bill-import duplicate detection: same invoice number for same party
    List<Transaction> findByCancelledAtIsNullAndInvoiceNumberIgnoreCaseAndPartyId(String invoiceNumber, Long partyId)

    /**
     * Bill-import duplicate detection: check if invoice number exists for ANY party.
     * Used to warn user about possible duplicates even if party isn't matched.
     */
    List<Transaction> findByCancelledAtIsNullAndInvoiceNumberIgnoreCase(String invoiceNumber)

    @Query("SELECT DISTINCT t FROM Transaction t LEFT JOIN FETCH t.paymentHistory WHERE t.id = :id")
    Optional<Transaction> findByIdWithPayments(@Param("id") Long id)

    @Query("SELECT DISTINCT t FROM Transaction t LEFT JOIN FETCH t.paymentHistory WHERE t.party.id = :partyId")
    List<Transaction> findByPartyIdWithPayments(@Param("partyId") Long partyId)

    @Query("SELECT DISTINCT t FROM Transaction t LEFT JOIN FETCH t.paymentHistory WHERE t.transactionDate BETWEEN :from AND :to ORDER BY t.transactionDate DESC")
    List<Transaction> findByTransactionDateBetweenWithPayments(LocalDateTime from, LocalDateTime to)

    @Query("SELECT DISTINCT t FROM Transaction t LEFT JOIN FETCH t.paymentHistory WHERE t.party.id = :partyId AND t.transactionDate BETWEEN :from AND :to ORDER BY t.transactionDate DESC")
    List<Transaction> findByPartyIdAndTransactionDateBetweenWithPayments(Long partyId, LocalDateTime from, LocalDateTime to)

    /**
     * Find transaction by ID with pessimistic WRITE lock and eager-loaded payments.
     * Prevents concurrent payment modifications and ensures consistent payment state.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT DISTINCT t FROM Transaction t LEFT JOIN FETCH t.paymentHistory WHERE t.id = :id")
    Optional<Transaction> findByIdWithPaymentsForUpdate(@Param("id") Long id)

    @Query("SELECT DISTINCT t FROM Transaction t JOIN FETCH t.party LEFT JOIN FETCH t.product WHERE LOWER(t.party.name) LIKE LOWER(CONCAT('%', :query, '%')) ESCAPE '\\' OR LOWER(t.invoiceNumber) LIKE LOWER(CONCAT('%', :query, '%')) ESCAPE '\\' OR LOWER(t.remarks) LIKE LOWER(CONCAT('%', :query, '%')) ESCAPE '\\' OR LOWER(t.notes) LIKE LOWER(CONCAT('%', :query, '%')) ESCAPE '\\' " +
        "OR (t.type = com.trading.app.entity.ledger.TransactionType.SALE AND COALESCE(t.invoiceNumber, '') = '' AND CONCAT(t.financialYear, '/', CAST(t.fySequence AS string)) = :query) ORDER BY t.transactionDate DESC")
    List<Transaction> searchByQuery(@Param("query") String query)

    @Modifying
    @Query("UPDATE Transaction t SET t.closedAt = CURRENT_TIMESTAMP WHERE t.financialYear = :financialYear AND t.closedAt IS NULL")
    int closeFinancialYear(@Param("financialYear") String financialYear)

    // One row per (financial year, closed?) pair — lets FinancialYearService list closed and
    // closable years without loading every row. Tenant filter applies (JPQL).
    @Query("SELECT DISTINCT t.financialYear, CASE WHEN t.closedAt IS NULL THEN false ELSE true END FROM Transaction t WHERE t.financialYear IS NOT NULL")
    List<Object[]> findFinancialYearClosedFlags()
}
