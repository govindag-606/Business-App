package com.trading.app.entity.party

import groovy.transform.ToString
import jakarta.persistence.*
import jakarta.persistence.Version
import jakarta.validation.constraints.*
import org.hibernate.annotations.TenantId
import org.springframework.format.annotation.DateTimeFormat
import java.time.LocalDate

@Entity
@ToString(includeNames = true)
@Table(name = "party",
       uniqueConstraints = @UniqueConstraint(columnNames = ["owner_user_id", "name"], name = "uk_party_owner_name"))
class Party {

    @TenantId
    @Column(name = "owner_user_id")
    Long ownerUserId


    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    @NotBlank(message = "Party name cannot be blank")
    @Size(min = 2, max = 255, message = "Party name must be between 2 and 255 characters")
    String name

    @Size(max = 100, message = "Contact person name cannot exceed 100 characters")
    String contactPerson

    @Size(max = 20, message = "Phone number cannot exceed 20 characters")
    @Pattern(regexp = '^[0-9\\-\\+\\(\\)\\s]*$', message = 'Phone number contains invalid characters')
    String phone

    @Size(max = 500, message = "Address cannot exceed 500 characters")
    String address

    @NotNull(message = "Party type must be specified")
    @Enumerated(EnumType.STRING)
    PartyType type

    // REMOVED: creditLimit
    @DecimalMin(value = "0", message = "Opening balance cannot be negative")
    BigDecimal openingBalance = 0.0  // IMMUTABLE after creation. Positive = they owe us, Negative = we owe them (from before app usage)
                                     // Stored as CashPayment(paymentMode=OPENING) for audit trail

    @Transient
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    LocalDate openingBalanceDate

    // currentBalance is signed: positive = they owe us (BUYER sales due),
    // negative = we owe them (SUPPLIER purchase due). See BalanceCalculator.recalculatePartyBalance.
    BigDecimal currentBalance = 0.0

    /**
     * Advance balance split into two non-negative fields — eliminates the prior signed convention.
     *
     *   advanceReceived ≥ 0 — party paid us cash in advance; we owe them goods (or refund).
     *                          Usable to settle SALE transactions.
     *
     *   advanceGiven    ≥ 0 — we paid party cash in advance; they owe us goods (or delivery).
     *                          Usable to settle PURCHASE transactions.
     *
     * Net signed balance (= old advanceBalance) is exposed via the @Transient getAdvanceBalance()
     * for back-compat with templates and reports. Internal services use the explicit fields.
     */
    @DecimalMin(value = "0", message = "advanceReceived cannot be negative")
    BigDecimal advanceReceived = 0.0

    @DecimalMin(value = "0", message = "advanceGiven cannot be negative")
    BigDecimal advanceGiven = 0.0

    /** Signed net balance for back-compat readers. +ve = received > given. */
    @Transient
    BigDecimal getAdvanceBalance() {
        return (this.advanceReceived ?: 0.0G) - (this.advanceGiven ?: 0.0G)
    }

    @DecimalMin(value = "0", message = "Advance limit must be non-negative")
    BigDecimal advanceLimit = 0.0         // Max advance we'll accept from this party (0 = unlimited)

    @DecimalMin(value = "0", message = "Credit limit must be non-negative")
    BigDecimal creditLimit = 0.0           // Max we'll allow them to owe us (0 = unlimited)

    @DecimalMin(value = "0", message = "GST rate cannot be negative")
    @DecimalMax(value = "100", message = "GST rate cannot exceed 100")
    BigDecimal gstRate                     // Optional: party's GST rate (if GST-registered); null if not applicable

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

    /** Can we accept more advance receipts from this party? Limit applies to advanceReceived only. */
    boolean canAcceptMoreAdvance(BigDecimal proposedAdvanceAmount) {
        if (advanceLimit == 0) return true  // 0 means unlimited
        return ((advanceReceived ?: 0.0G) + proposedAdvanceAmount) <= advanceLimit
    }

    /** Check if credit limit will be exceeded. */
    boolean canExtendMoreCredit(BigDecimal proposedDueAmount) {
        if (creditLimit == 0) return true   // 0 means unlimited
        BigDecimal currentDue = (currentBalance > 0) ? currentBalance : 0.0G
        return (currentDue + proposedDueAmount) <= creditLimit
    }

    /** How much more advance can we accept? (Against advanceReceived, since the limit caps that side.) */
    BigDecimal getAdvanceHeadroom() {
        if (advanceLimit == 0) return BigDecimal.valueOf(Long.MAX_VALUE)
        return advanceLimit - (advanceReceived ?: 0.0G)
    }

    /**
     * Get credit headroom (how much more credit can be extended).
     */
    BigDecimal getCreditHeadroom() {
        if (creditLimit == 0) return BigDecimal.valueOf(Long.MAX_VALUE)
        BigDecimal currentDue = (currentBalance > 0) ? currentBalance : 0.0
        return creditLimit - currentDue
    }
}
