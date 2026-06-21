package com.trading.app.entity

import groovy.transform.ToString
import javax.persistence.*
import javax.persistence.Version
import javax.validation.constraints.*

@Entity
@ToString(includeNames = true)
@Table(name = "party", uniqueConstraints = @UniqueConstraint(columnNames = "name", name = "uk_party_name"))
class Party {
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

    // currentBalance is signed: positive = they owe us (BUYER sales due),
    // negative = we owe them (SUPPLIER purchase due). See BalanceCalculator.recalculatePartyBalance.
    BigDecimal currentBalance = 0.0

    /**
     * Advance balance with SIGNED convention (inverted and counterintuitive).
     *
     * POSITIVE (+) = "We received advance credit"
     *   - Supplier/buyer gave us advance money
     *   - Opening balance where party owes us (from before app usage)
     *   - For PURCHASE: we CANNOT use this (wrong direction)
     *   - For SALE: we CAN use this (they can apply to settlement)
     *
     * NEGATIVE (-) = "We gave advance credit"
     *   - We gave supplier/buyer advance money
     *   - Opening balance where we owe them (from before app usage)
     *   - For PURCHASE: we CAN use this (they can apply to settlement)
     *   - For SALE: we CANNOT use this (wrong direction)
     *
     * ZERO (0) = "No advance outstanding"
     *   - No advance given or received
     *   - All previous advances settled
     *
     * See ADVANCE_BALANCE_SEMANTICS.md for detailed explanation, examples,
     * and debugging guide. This field is updated via:
     *   - AdvanceBalanceCalculator.adjustAdvanceBalance()
     *   - AdvanceRefundService.refundAdvance()
     *   - PartyService.recalculatePartyBalance()
     *
     * CRITICAL: Do NOT modify this field directly. Always use the service methods above.
     * Direct modification breaks audit trail and balance consistency.
     */
    BigDecimal advanceBalance = 0.0

    @DecimalMin(value = "0", message = "Advance limit must be non-negative")
    BigDecimal advanceLimit = 0.0         // Max advance we'll accept from this party (0 = unlimited)

    @DecimalMin(value = "0", message = "Credit limit must be non-negative")
    BigDecimal creditLimit = 0.0           // Max we'll allow them to owe us (0 = unlimited)

    @Version Long version = 0L
    Date dateCreated = new Date()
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

    /**
     * Check if we can accept more advance from this party.
     */
    boolean canAcceptMoreAdvance(BigDecimal proposedAdvanceAmount) {
        if (advanceLimit == 0) return true  // 0 means unlimited
        BigDecimal currentAdvance = (advanceBalance > 0) ? advanceBalance : 0.0
        return (currentAdvance + proposedAdvanceAmount) <= advanceLimit
    }

    /**
     * Check if credit limit will be exceeded.
     */
    boolean canExtendMoreCredit(BigDecimal proposedDueAmount) {
        if (creditLimit == 0) return true   // 0 means unlimited
        BigDecimal currentDue = (currentBalance > 0) ? currentBalance : 0.0
        return (currentDue + proposedDueAmount) <= creditLimit
    }

    /**
     * Get advance headroom (how much more can be advanced).
     */
    BigDecimal getAdvanceHeadroom() {
        if (advanceLimit == 0) return BigDecimal.valueOf(Long.MAX_VALUE)
        BigDecimal currentAdvance = (advanceBalance > 0) ? advanceBalance : 0.0
        return advanceLimit - currentAdvance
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
