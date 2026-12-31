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

    @Size(max = 15, message = "Phone number cannot exceed 15 characters")
    String phone

    @Size(max = 500, message = "Address cannot exceed 500 characters")
    String address

    @NotNull(message = "Party type must be specified")
    @Enumerated(EnumType.STRING)
    PartyType type

    @NotNull(message = "Party category must be specified")
    @Enumerated(EnumType.STRING)
    PartyCategory category = PartyCategory.INDIVIDUAL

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

    @DecimalMin(value = "0", message = "Max transaction amount must be non-negative")
    BigDecimal maxTransactionAmount          // Per-party sanity cap.
                                              //   NULL = no cap (unlimited)
                                              //   0    = literal zero cap (blocks any positive txn)
                                              //   X    = block anything above ₹X
                                              // Catches accidental ₹10 Cr instead of ₹10 L. Default NULL
                                              // on new parties — user opts in explicitly.

    @Column(length = 15)
    String gstNumber                       // Optional: party's GSTIN (15 chars); null if not GST-registered

    // Marks the firm's internal "Walk-in Customer" party. Auto-seeded per firm (V9 migration +
    // AdminUserController on new firm creation). Hidden from party dropdowns and lists; serves as
    // the FK target for walk-in transactions whose actual customer identity is stored on
    // Transaction.customerName / customerPhone (per-transaction snapshot, no master record).
    @Column(name = "is_walk_in", nullable = false)
    Boolean isWalkIn = false

    @Version Long version = 0L
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    @Temporal(TemporalType.TIMESTAMP)
    Date dateCreated = new Date()
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    @Temporal(TemporalType.TIMESTAMP)
    Date lastUpdated = new Date()

    private static String blankToNull(String s) {
        return (s == null || s.trim().isEmpty()) ? null : s.trim()
    }

    @PrePersist
    void onPersist() {
        this.dateCreated = this.dateCreated ?: new Date()
        this.lastUpdated = new Date()
        this.phone = blankToNull(this.phone)
    }

    @PreUpdate
    void onUpdate() {
        this.lastUpdated = new Date()
        this.phone = blankToNull(this.phone)
    }

    boolean isRegistered() {
        return gstNumber?.trim() ? true : false
    }

    /** Per-party single-transaction amount cap. null means no cap; 0 is a zero cap. */
    // NULL cap → unlimited (no restriction). 0 cap → literal zero (blocks any positive amount).
    // Positive cap → amount must be ≤ cap.
    boolean isWithinMaxTransactionAmount(BigDecimal amount) {
        if (maxTransactionAmount == null) return true
        return (amount ?: 0.0G) <= maxTransactionAmount
    }
}
