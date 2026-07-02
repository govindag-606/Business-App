package com.trading.app.entity

import groovy.transform.ToString
import org.hibernate.annotations.TenantId
import org.springframework.format.annotation.DateTimeFormat
import jakarta.persistence.*
import jakarta.persistence.Version
import java.time.LocalDate
import java.time.LocalDateTime
import jakarta.validation.constraints.*

@Entity
@ToString(includeNames = true)
@Table(name = "cash_payment")
class CashPayment {

    @TenantId
    @Column(name = "owner_user_id")
    Long ownerUserId

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    @NotNull(message = "Party must be associated with cash payment")
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "party_id")
    Party party

    @NotNull(message = "Payment date cannot be null")
    @PastOrPresent(message = "Payment date cannot be in the future")
    LocalDate paymentDate = LocalDate.now()

    // Wall-clock moment the row was created — ledger uses this for second-precision display.
    LocalDateTime createdAt = LocalDateTime.now()

    @NotNull(message = "Payment amount cannot be null")
    @DecimalMin(value = "0.01", message = "Payment amount must be greater than zero")
    BigDecimal amount = 0.0

    @NotBlank(message = "Description cannot be empty")
    @Size(max = 500, message = "Description cannot exceed 500 characters")
    String description

    @NotNull(message = "Payment mode must be specified")
    @Enumerated(EnumType.STRING)
    PaymentMode paymentMode = PaymentMode.CASH

    @NotNull(message = "Payment type must be specified")
    @Enumerated(EnumType.STRING)
    PaymentType type // RECEIVED, PAID

    @Size(max = 100, message = "Reference number cannot exceed 100 characters")
    String referenceNumber

    @Size(max = 500, message = "Remarks cannot exceed 500 characters")
    String remarks

    // Which cash/bank account this payment went into or came from.
    // Nullable — existing payments without account tracking are unaffected.
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "account_id")
    Account account

    // For reversals/corrections: links to the original payment this reverses
    // E.g., if original was RECEIVED ₹1000, reversal is PAID ₹1000 with linkedTo=originalId
    // Nullable; only set for reversal entries
    @Column(name = "linked_to_id")
    Long linkedToId

    // Bank reconciliation: tracks whether payment has been matched to bank statement
    @Enumerated(EnumType.STRING)
    @Column(name = "reconciliation_status")
    ReconciliationStatus reconciliationStatus = ReconciliationStatus.PENDING

    @Temporal(TemporalType.TIMESTAMP)
    @Column(name = "reconciliation_date")
    Date reconciliationDate

    @Version Long version = 0L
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
}

enum PaymentType {
    RECEIVED, // When buyer pays us for credit
    PAID      // When we pay supplier for credit
}