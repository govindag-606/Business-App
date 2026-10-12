package com.trading.app.entity.ledger

import jakarta.persistence.*
import jakarta.validation.constraints.NotBlank
import org.hibernate.annotations.TenantId

/**
 * Per-tenant, per-FY monotonic counter for invoice sequence numbers.
 * One row per (owner_user_id, financialYear). Counter is incremented atomically
 * under a pessimistic write lock in InvoiceSequenceService. Gaps are allowed
 * (if a transaction fails after allocating a number, the counter stays advanced).
 */
@Entity
@Table(name = "invoice_counter",
       uniqueConstraints = @UniqueConstraint(columnNames = ["owner_user_id", "financial_year"],
                                             name = "uk_invoice_counter_tenant_fy"))
class InvoiceCounter {

    @TenantId
    @Column(name = "owner_user_id")
    Long ownerUserId

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    @NotBlank
    @Column(name = "financial_year", length = 10, nullable = false)
    String financialYear

    @Column(nullable = false)
    Long counter = 0L

    @Version
    Long version = 0L
}
