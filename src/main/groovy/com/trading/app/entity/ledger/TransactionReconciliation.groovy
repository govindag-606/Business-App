package com.trading.app.entity.ledger

import com.trading.app.entity.ReconciliationStatus
import jakarta.persistence.*
import org.hibernate.annotations.TenantId
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * Reconciliation record linking a Transaction to a bank statement entry.
 * Tracks matching status (PENDING, MATCHED, UNMATCHED, MANUAL_OVERRIDE).
 */
@Entity
@Table(name = "transaction_reconciliation", indexes = [
    @Index(name = "idx_txn_id", columnList = "transaction_id"),
    @Index(name = "idx_status", columnList = "status")
])
class TransactionReconciliation {

    @TenantId
    @Column(name = "owner_user_id")
    Long ownerUserId


    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "transaction_id", nullable = false)
    Transaction transaction

    @Column(name = "bank_statement_date")
    LocalDate bankStatementDate

    @Column(name = "bank_statement_amount", nullable = false)
    BigDecimal bankStatementAmount = 0.0G

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    ReconciliationStatus status = ReconciliationStatus.PENDING

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "matched_payment_id")
    PaymentHistory matchedPaymentHistory

    @Column(length = 500)
    String notes

    @Column(name = "reconciliation_date")
    LocalDateTime reconciliationDate

    @Column(name = "created_by")
    String createdBy

    @Column(name = "created_at", updatable = false)
    LocalDateTime createdAt

    @PrePersist
    protected void onCreate() {
        createdAt = LocalDateTime.now()
    }
}
