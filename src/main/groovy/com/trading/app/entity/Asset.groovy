package com.trading.app.entity

import groovy.transform.ToString
import org.hibernate.annotations.TenantId
import org.springframework.format.annotation.DateTimeFormat
import jakarta.persistence.*
import java.math.RoundingMode
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import jakarta.validation.constraints.*

/**
 * Fixed asset owned by the business: equipment, vehicles, furniture, shop improvements.
 * Depreciation is straight-line and computed on read (valueAt) — no scheduled posting,
 * no monthly accrual table. If depreciationRatePercent is null, asset holds its cost.
 */
@Entity
@ToString(includeNames = true)
@Table(name = "asset")
class Asset {

    @TenantId
    @Column(name = "owner_user_id")
    Long ownerUserId

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    @NotBlank(message = "Asset name cannot be blank")
    @Size(min = 2, max = 200)
    String name

    @NotNull(message = "Acquisition date cannot be null")
    @PastOrPresent(message = "Acquisition date cannot be in the future")
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)  // edit form must render it back as yyyy-MM-dd
    LocalDate acquiredOn

    @NotNull(message = "Cost cannot be null")
    @DecimalMin(value = "0.01", message = "Cost must be greater than zero")
    BigDecimal cost = 0.0

    @DecimalMin(value = "0", message = "Depreciation rate cannot be negative")
    @DecimalMax(value = "100", message = "Depreciation rate cannot exceed 100%/year")
    BigDecimal depreciationRatePercent  // null = no depreciation (holds book value)

    @PastOrPresent(message = "Disposal date cannot be in the future")
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)  // edit form must render it back as yyyy-MM-dd
    LocalDate disposedOn  // null = still held

    @Size(max = 500)
    String description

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

    /**
     * Book value on a given date. Straight-line, floored at zero.
     * Disposed asset returns 0 from disposal date onward.
     */
    @Transient
    BigDecimal valueAt(LocalDate asOf) {
        if (asOf == null) asOf = LocalDate.now()
        if (disposedOn != null && !asOf.isBefore(disposedOn)) return 0.0G
        if (acquiredOn == null || cost == null) return 0.0G
        if (asOf.isBefore(acquiredOn)) return 0.0G
        BigDecimal c = cost
        if (depreciationRatePercent == null || depreciationRatePercent <= 0.0G) return c
        // 365.25 absorbs the ~0.25 day-per-year leap drift so a 20-year depreciation isn't under-counted
        BigDecimal yearsElapsed = BigDecimal.valueOf(ChronoUnit.DAYS.between(acquiredOn, asOf)).divide(365.25G, 6, RoundingMode.HALF_UP)
        BigDecimal depreciated = c.multiply(depreciationRatePercent).multiply(yearsElapsed).divide(100.0G, 2, RoundingMode.HALF_UP)
        BigDecimal remaining = c.subtract(depreciated)
        return remaining.compareTo(0.0G) < 0 ? 0.0G : remaining.setScale(2, RoundingMode.HALF_UP)
    }
}
