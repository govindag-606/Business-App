package com.trading.app.entity

import com.trading.app.entity.account.Account
import groovy.transform.ToString
import org.hibernate.annotations.TenantId
import org.springframework.format.annotation.DateTimeFormat
import jakarta.persistence.*
import java.time.LocalDate
import jakarta.validation.constraints.*

/**
 * Secondary source of income (not a party sale): bank interest, owner capital injection,
 * refunds, asset sales, etc. Mirrors Expense structure for symmetry — contributes positively
 * to AccountService.computeBalance via AccountRepository.sumIncomeByAccountId.
 */
@Entity
@ToString(includeNames = true)
@Table(name = "income")
class Income {

    @TenantId
    @Column(name = "owner_user_id")
    Long ownerUserId

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    @NotNull(message = "Income date cannot be null")
    @PastOrPresent(message = "Income date cannot be in the future")
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)  // th:field must render it as yyyy-MM-dd
    LocalDate incomeDate = LocalDate.now()

    @NotNull(message = "Income amount cannot be null")
    @DecimalMin(value = "1", message = "Income amount must be at least ₹1")
    BigDecimal amount = 0.0

    @Enumerated(EnumType.STRING)
    IncomeCategory category

    @NotBlank(message = "Income description cannot be blank")
    @Size(min = 3, max = 500, message = "Description must be between 3 and 500 characters")
    String description

    @Size(max = 100, message = "Received from cannot exceed 100 characters")
    String receivedFrom       // optional: who paid us

    @Size(max = 100, message = "Voucher number cannot exceed 100 characters")
    String referenceNumber

    @Size(max = 500, message = "Remarks cannot exceed 500 characters")
    String remarks

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "account_id")
    Account account

    @Size(max = 10, message = "Financial year cannot exceed 10 characters")
    String financialYear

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
