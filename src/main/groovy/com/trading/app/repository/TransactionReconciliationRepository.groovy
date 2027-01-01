package com.trading.app.repository

import com.trading.app.entity.ledger.TransactionReconciliation
import com.trading.app.entity.ReconciliationStatus
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository

@Repository
interface TransactionReconciliationRepository extends JpaRepository<TransactionReconciliation, Long> {
    List<TransactionReconciliation> findByStatus(ReconciliationStatus status)
    List<TransactionReconciliation> findByTransactionId(Long transactionId)
    Long countByStatus(ReconciliationStatus status)
    List<TransactionReconciliation> findByStatusOrderByCreatedAtDesc(ReconciliationStatus status)

    /** The matched payment is going away or changing, so its bank statement line is open again. */
    @Modifying(flushAutomatically = true)
    @Query("UPDATE TransactionReconciliation r SET r.matchedPaymentHistory = NULL, r.reconciliationDate = NULL, r.status = com.trading.app.entity.ReconciliationStatus.PENDING WHERE r.matchedPaymentHistory.id = :paymentId")
    int reopenLinesMatchedTo(@Param("paymentId") Long paymentId)
}
