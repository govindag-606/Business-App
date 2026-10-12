package com.trading.app.entity.account

import groovy.transform.ToString
import jakarta.persistence.*
import jakarta.persistence.Version
import jakarta.validation.constraints.*
import org.hibernate.annotations.TenantId
import org.springframework.format.annotation.DateTimeFormat

@Entity
@ToString(includeNames = true)
@Table(name = "account",
       uniqueConstraints = @UniqueConstraint(columnNames = ["owner_user_id", "accountNumber"], name = "uk_account_owner_number"))
class Account {

    @TenantId
    @Column(name = "owner_user_id")
    Long ownerUserId


    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    // For BANK: legal name registered with the bank (KYC name) — this is also
    // what identifies the row across the app and appears on invoices.
    // For CASH: just a label (e.g. "Cash in Hand").
    // DB column stays `name` for backward-compat; the old `account_holder_name`
    // column is orphaned by ddl-auto=update (harmless).
    @NotBlank(message = "Account holder name cannot be blank")
    @Size(min = 2, max = 255, message = "Account holder name must be between 2 and 255 characters")
    @Column(name = "name")
    String accountHolderName

    @NotNull(message = 'Account type must be specified')
    @Enumerated(EnumType.STRING)
    AccountType type                  // CASH, BANK

    @Size(max = 100, message = "Bank name cannot exceed 100 characters")
    String bankName              // for BANK type only

    @Size(max = 50, message = "Account number cannot exceed 50 characters")
    String accountNumber         // for BANK type only

    @Size(max = 20, message = 'IFSC code cannot exceed 20 characters')
    @Pattern(regexp = '^[A-Z0-9]*$', message = 'IFSC code must contain only uppercase letters and digits')
    String ifscCode              // for BANK type only

    @Size(max = 100, message = "Bank branch cannot exceed 100 characters")
    String bankBranch            // for BANK type only

    @DecimalMin(value = "0", message = "Opening balance cannot be negative")
    @DecimalMax(value = "999999999999", message = "Opening balance cannot exceed 999,999,999,999")
    BigDecimal openingBalance = 0.0

    Boolean active = true        // soft delete / deactivate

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

