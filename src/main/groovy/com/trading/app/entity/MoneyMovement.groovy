package com.trading.app.entity

import jakarta.persistence.*
import org.springframework.format.annotation.DateTimeFormat
import org.hibernate.annotations.TenantId
import jakarta.validation.constraints.*

/** Shared columns for Transaction and AccountTransfer. */
@MappedSuperclass
abstract class MoneyMovement {

    @TenantId
    @Column(name = "firm_id")
    Long firmId

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    @NotNull(message = "Amount cannot be null")
    @DecimalMax(value = "999999999999", message = "Amount cannot exceed 999,999,999,999")
    BigDecimal amount = 0.0

    @AssertTrue(message = "Amount must be greater than zero")
    boolean isWorthSomething() { amount == null || amount >= 0.01G }

    @Size(max = 500, message = "Description cannot exceed 500 characters")
    String description

    // Bank reconciliation: track if this movement matches bank statement
    @Enumerated(EnumType.STRING)
    @Column(name = "reconciliation_status")
    ReconciliationStatus reconciliationStatus = ReconciliationStatus.PENDING

    @Temporal(TemporalType.TIMESTAMP)
    @Column(name = "reconciliation_date")
    Date reconciliationDate

    @Version
    Long version = 0L

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    @Temporal(TemporalType.TIMESTAMP)
    Date dateCreated = new Date()

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    @Temporal(TemporalType.TIMESTAMP)
    Date lastUpdated = new Date()
}
