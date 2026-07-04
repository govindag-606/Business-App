package com.trading.app.repository

import com.trading.app.entity.ledger.TransactionReconciliation
import com.trading.app.entity.ReconciliationStatus
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.stereotype.Repository

@Repository
interface TransactionReconciliationRepository extends JpaRepository<TransactionReconciliation, Long> {
    List<TransactionReconciliation> findByStatus(ReconciliationStatus status)
    List<TransactionReconciliation> findByTransactionId(Long transactionId)
    Long countByStatus(ReconciliationStatus status)
    List<TransactionReconciliation> findByStatusOrderByCreatedAtDesc(ReconciliationStatus status)
}
