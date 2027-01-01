package com.trading.app.repository

import com.trading.app.entity.account.Account
import com.trading.app.entity.account.AccountType
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository

@Repository
interface AccountRepository extends JpaRepository<Account, Long> {

    /** Locks the row, so that two changes to one loan do not both pass the check on what is still owed. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM Account a WHERE a.id = :id")
    Optional<Account> findByIdForUpdate(@Param("id") Long id)

    // Active accounts of a given type (BANK/CASH), name-sorted — for pick-lists.
    List<Account> findByTypeAndActiveTrueOrderByAccountHolderNameAsc(AccountType type)

    // The current firm's chart-of-accounts (system) account with this name, or null if not seeded.
    // The one shared lookup for "Capital A/c", "Sales", "Customer Advances", ... (tenant filter applies).
    Account findFirstByIsSystemTrueAndAccountHolderName(String accountHolderName)

    // Party sub-ledger account (one per party per firm). Indexed by PARTY_ID; tenant filter applies.
    Account findFirstByPartyId(Long partyId)

    /**
     * Sum of all CashPayments RECEIVED into a specific account
     */
    @Query("SELECT COALESCE(SUM(p.amount), 0) FROM CashPayment p WHERE p.account.id = :accountId AND p.type = com.trading.app.entity.ledger.PaymentType.RECEIVED")
    BigDecimal sumCashReceivedByAccountId(@Param("accountId") Long accountId)

    /**
     * Sum of all CashPayments PAID from a specific account
     */
    @Query("SELECT COALESCE(SUM(p.amount), 0) FROM CashPayment p WHERE p.account.id = :accountId AND p.type = com.trading.app.entity.ledger.PaymentType.PAID")
    BigDecimal sumCashPaidByAccountId(@Param("accountId") Long accountId)

    /**
     * Sum of all Expenses debited from a specific account
     */
    @Query("SELECT COALESCE(SUM(e.amount), 0) FROM Expense e WHERE e.account.id = :accountId")
    BigDecimal sumExpensesByAccountId(@Param("accountId") Long accountId)

    /**
     * Sum of transaction PaymentHistory rows received INTO this account (sale collections).
     * Excludes ADVANCE-mode rows (those are advance-reuse, not fresh cash).
     */
    @Query("""SELECT COALESCE(SUM(p.amount), 0)
              FROM PaymentHistory p
              WHERE p.account.id = :accountId
                AND p.paymentMode <> 'ADVANCE'
                AND p.transaction.type = 'SALE'""")
    BigDecimal sumPaymentHistoryReceivedByAccountId(@Param("accountId") Long accountId)

    /**
     * Sum of transaction PaymentHistory rows paid FROM this account (purchase settlements).
     */
    @Query("""SELECT COALESCE(SUM(p.amount), 0)
              FROM PaymentHistory p
              WHERE p.account.id = :accountId
                AND p.paymentMode <> 'ADVANCE'
                AND p.transaction.type = 'PURCHASE'""")
    BigDecimal sumPaymentHistoryPaidByAccountId(@Param("accountId") Long accountId)
}
