package com.trading.app.repository

import com.trading.app.entity.PaymentHistory
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository

@Repository
interface PaymentHistoryRepository extends JpaRepository<PaymentHistory, Long> {
    List<PaymentHistory> findByTransactionId(Long transactionId)
    List<PaymentHistory> findByTransactionIdOrderByPaymentDateDesc(Long transactionId)
    List<PaymentHistory> findByTransactionIdOrderByPaymentDateAsc(Long transactionId)

    /**
     * Find all payment history for a transaction with eager-loaded accounts.
     */
    @Query("SELECT p FROM PaymentHistory p LEFT JOIN FETCH p.account WHERE p.transaction.id = :transactionId ORDER BY p.paymentDate DESC")
    List<PaymentHistory> findByTransactionIdWithAccounts(@Param("transactionId") Long transactionId)

    /**
     * Find all payments using a specific account (for delete validations).
     */
    List<PaymentHistory> findByAccountId(Long accountId)
}