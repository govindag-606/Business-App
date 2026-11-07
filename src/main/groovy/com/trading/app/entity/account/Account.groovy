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

    // User-facing sub-type for Cash/Bank/Loan accounts. NULL for chart-of-accounts rows
    // (Sales, Rent, Capital, Debtors, etc.) — those are classified by `category` only
    // and are never shown in Cash/Bank account pickers.
    @Enumerated(EnumType.STRING)
    AccountType type

    // Double-entry classification (one of the five standard categories).
    // Nullable here only so existing rows survive the ddl-auto column-add;
    // StartupSeed.backfillAccountCategory() populates it on boot. Phase 2+ assumes non-null.
    @Enumerated(EnumType.STRING)
    AccountCategory category

    // true = seeded chart-of-accounts entry (Capital A/c, Debtors control, Sales, Rent, etc).
    // Cannot be deleted or renamed by the user. Set by ChartOfAccountsSeeder (Phase 1).
    Boolean isSystem = false

    // Parent in the control-account hierarchy (e.g. a party sub-ledger points to Debtors).
    // Nullable — top-level chart accounts have no parent.
    Long parentAccountId

    // When set, this account IS a party sub-ledger (one row per debtor / creditor).
    // Nullable — regular accounts have no party link.
    Long partyId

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
        // Chart-of-accounts rows must have type == NULL (classified only by category)
        // to prevent confusion with Cash/Bank/Liability physical accounts.
        if (this.isSystem && this.type != null && this.type != AccountType.LIABILITY) {
            throw new IllegalArgumentException("System account '${this.accountHolderName}' must have type=NULL (not ${this.type}). Use category for chart classification.")
        }
    }

    @PreUpdate
    void onUpdate() {
        this.lastUpdated = new Date()
    }
}

