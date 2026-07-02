package com.trading.app.entity

import jakarta.persistence.*
import org.hibernate.annotations.TenantId
import org.springframework.format.annotation.DateTimeFormat
import java.time.LocalDate
import jakarta.validation.constraints.*

/**
 * Explicit refund record for advance balance adjustments.
 * Tracks refunds issued to parties from their advance balance.
 * Provides audit trail for all advance refund transactions.
 */
@Entity
@Table(name = "advance_refund")
class AdvanceRefund {

    @TenantId
    @Column(name = "owner_user_id")
    Long ownerUserId


    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    @NotNull(message = "Party must be specified for refund")
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "party_id")
    Party party

    @NotNull(message = "Payment must be specified for refund")
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "cash_payment_id")
    CashPayment cashPayment

    @NotNull(message = "Refund date cannot be null")
    @PastOrPresent(message = "Refund date cannot be in the future")
    LocalDate refundDate = LocalDate.now()

    @NotNull(message = "Refund amount cannot be null")
    @DecimalMin(value = "0.01", message = "Refund amount must be greater than zero")
    BigDecimal amount = 0.0

    @NotBlank(message = "Refund reason cannot be blank")
    @Size(min = 3, max = 500, message = "Reason must be between 3 and 500 characters")
    String reason

    @Size(max = 500, message = "Remarks cannot exceed 500 characters")
    String remarks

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

    @Override
    String toString() {
        return "AdvanceRefund[id=$id, party=${party?.name}, amount=$amount, date=$refundDate]"
    }
}
