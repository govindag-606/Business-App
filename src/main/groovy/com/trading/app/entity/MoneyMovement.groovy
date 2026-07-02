package com.trading.app.entity

import jakarta.persistence.*
import org.springframework.format.annotation.DateTimeFormat
import org.hibernate.annotations.TenantId
import jakarta.validation.constraints.*

/**
 * Abstract base class for financial movements (transactions and transfers).
 * Captures shared fields: tenant id, unique identity, amount, reconciliation, and audit trail.
 *
 * Entity-specific behavior (business rules, relationships, lifecycle hooks) belongs in subclasses.
 * Inheritance is data-model focused, not behavioral.
 *
 * IMPORTANT: This uses mapping from concrete subclasses (SINGLE_TABLE with per-table overrides).
 * To preserve existing table schemas, do NOT use @Entity here. Subclasses must handle persistence.
 */
@MappedSuperclass
abstract class MoneyMovement {

    @TenantId
    @Column(name = "owner_user_id")
    Long ownerUserId

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    @NotNull(message = "Amount cannot be null")
    @DecimalMin(value = "0.01", message = "Amount must be greater than zero")
    @DecimalMax(value = "999999999999", message = "Amount cannot exceed 999,999,999,999")
    BigDecimal amount = 0.0

    @Size(max = 500, message = "Description cannot exceed 500 characters")
    String description

    // Bank reconciliation: track if this movement matches bank statement
    @Enumerated(EnumType.STRING)
    @Column(name = "reconciliation_status")
    ReconciliationStatus reconciliationStatus = ReconciliationStatus.PENDING

    @Temporal(TemporalType.TIMESTAMP)
    @Column(name = "reconciliation_date")
    Date reconciliationDate

    // For reversals: links to the original movement this reverses
    // E.g., if original was PURCHASE type, reversal is SALE type with linkedToId=originalId
    // Nullable; only set for reversal entries
    @Column(name = "linked_to_id")
    Long linkedToId

    @Version
    Long version = 0L

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    @Temporal(TemporalType.TIMESTAMP)
    Date dateCreated = new Date()

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    @Temporal(TemporalType.TIMESTAMP)
    Date lastUpdated = new Date()
}
