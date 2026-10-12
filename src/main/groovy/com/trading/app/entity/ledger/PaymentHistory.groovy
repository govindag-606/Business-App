package com.trading.app.entity.ledger

import com.trading.app.entity.ReconciliationStatus
import com.trading.app.entity.account.Account
import jakarta.persistence.*
import org.hibernate.annotations.TenantId
import org.springframework.format.annotation.DateTimeFormat
import java.time.LocalDate
import java.time.LocalDateTime
import jakarta.validation.constraints.*

@Entity
@Table(name = "payment_history")
class PaymentHistory {

    @TenantId
    @Column(name = "owner_user_id")
    Long ownerUserId


    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    @NotNull(message = "Transaction must be associated with payment")
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "transaction_id")
    Transaction transaction

    @NotNull(message = "Payment amount cannot be null")
    @DecimalMin(value = "1", message = "Payment amount must be at least ₹1")
    BigDecimal amount = 0.0

    @NotNull(message = "Payment date cannot be null")
    @PastOrPresent(message = "Payment date cannot be in the future")
    LocalDate paymentDate

    // Wall-clock moment the row was created — ledger uses this for second-precision display.
    LocalDateTime createdAt = LocalDateTime.now()

    @NotNull(message = "Payment mode must be specified")
    @Enumerated(EnumType.STRING)
    PaymentMode paymentMode

    @Size(max = 100, message = "Reference number cannot exceed 100 characters")
    String referenceNumber

    @Size(max = 500, message = "Remarks cannot exceed 500 characters")
    String remarks

    // Cash/bank account this payment moved through. Null only for ADVANCE-mode payments
    // (no real cash moves — advance balance is just reused).
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "account_id")
    Account account

    // Bank reconciliation: tracks whether payment has been matched to bank statement
    @Enumerated(EnumType.STRING)
    @Column(name = "reconciliation_status")
    ReconciliationStatus reconciliationStatus = ReconciliationStatus.PENDING

    @Temporal(TemporalType.TIMESTAMP)
    @Column(name = "reconciliation_date")
    Date reconciliationDate

    // Audit fields
    @Version
    Long version = 0L

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    @Temporal(TemporalType.TIMESTAMP)
    Date dateCreated = new Date()
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    @Temporal(TemporalType.TIMESTAMP)
    Date lastUpdated = new Date()

    @PrePersist
    void onPersist() {
        this.dateCreated = this.dateCreated ?: new Date()
        this.lastUpdated = new Date()
    }

    @PreUpdate
    void onUpdate() {
        this.lastUpdated = new Date()
    }

    @Override
    String toString() {
        return "PaymentHistory[id=$id, amount=$amount, date=$paymentDate, mode=$paymentMode]"
    }

    // Equality by DB id when present (so the same persistent row loaded twice compares equal
    // and dedupes in a Set), identity fallback before insert (two unsaved rows are distinct).
    // This is what makes `Set<PaymentHistory>` on Transaction safe — see Transaction.paymentHistory.
    @Override
    boolean equals(Object other) {
        if (this.is(other)) return true
        if (!(other instanceof PaymentHistory)) return false
        PaymentHistory o = (PaymentHistory) other
        return this.id != null && this.id == o.id
    }

    @Override
    int hashCode() {
        return this.id != null ? this.id.hashCode() : System.identityHashCode(this)
    }
}

