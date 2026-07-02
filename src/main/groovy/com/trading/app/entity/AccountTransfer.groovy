package com.trading.app.entity

import groovy.transform.ToString
import org.hibernate.annotations.TenantId
import org.springframework.format.annotation.DateTimeFormat
import jakarta.persistence.*
import jakarta.validation.constraints.*
import java.time.LocalDate

@Entity
@ToString(includeNames = true)
@Table(name = "account_transfer")
class AccountTransfer {

    @TenantId
    @Column(name = "owner_user_id")
    Long ownerUserId

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    @NotNull(message = "From account must be specified")
    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "from_account_id")
    Account fromAccount

    @NotNull(message = "To account must be specified")
    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "to_account_id")
    Account toAccount

    @NotNull(message = "Transfer amount cannot be null")
    @DecimalMin(value = "0.01", message = "Transfer amount must be greater than zero")
    BigDecimal amount = 0.0

    @NotNull(message = "Transfer date cannot be null")
    @PastOrPresent(message = "Transfer date cannot be in the future")
    LocalDate transferDate = LocalDate.now()

    @Size(max = 500, message = "Description cannot exceed 500 characters")
    String description

    // Bank reconciliation: track if this transfer matches bank statement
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
