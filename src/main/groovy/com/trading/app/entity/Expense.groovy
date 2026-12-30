package com.trading.app.entity

import com.trading.app.entity.account.Account
import groovy.transform.ToString
import org.hibernate.annotations.TenantId
import org.springframework.format.annotation.DateTimeFormat
import jakarta.persistence.*
import java.time.LocalDate
import jakarta.validation.constraints.*

@Entity
@ToString(includeNames = true)
@Table(name = "expense")
class Expense {

    @TenantId
    @Column(name = "owner_user_id")
    Long ownerUserId


    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    @NotNull(message = "Expense date cannot be null")
    @PastOrPresent(message = "Expense date cannot be in the future")
    LocalDate expenseDate = LocalDate.now()

    @NotNull(message = "Expense amount cannot be null")
    @DecimalMin(value = "0.01", message = "Expense amount must be greater than zero")
    BigDecimal amount = 0.0

    @NotNull(message = "Expense category must be specified")
    @Enumerated(EnumType.STRING)
    ExpenseCategory category

    @NotBlank(message = "Expense description cannot be blank")
    @Size(min = 3, max = 500, message = "Description must be between 3 and 500 characters")
    String description  // mandatory: what is this expense for

    @Size(max = 100, message = "Paid to name cannot exceed 100 characters")
    String paidTo       // optional: person / vendor who received the payment

    @Size(max = 100, message = "Voucher number cannot exceed 100 characters")
    String referenceNumber

    @Size(max = 500, message = "Remarks cannot exceed 500 characters")
    String remarks

    // Which account (cash/bank) the money was taken from. Nullable — expense
    // recorded without account tracking if left blank.
    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "account_id")
    Account account

    // Financial year closing: marks which FY this expense belongs to (e.g. "2024-25")
    @Size(max = 10, message = "Financial year cannot exceed 10 characters")
    String financialYear  // e.g. "2024-25"

    // Timestamp when this expense was locked (financial year was closed).
    // Null = expense is active/editable. Non-null = locked (read-only).
    @Temporal(TemporalType.TIMESTAMP)
    Date closedAt

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    @Temporal(TemporalType.TIMESTAMP)
    Date dateCreated = new Date()
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    @Temporal(TemporalType.TIMESTAMP)
    Date lastUpdated = new Date()

    @Version
    Long version = 0L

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

