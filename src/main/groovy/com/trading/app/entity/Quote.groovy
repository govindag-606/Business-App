package com.trading.app.entity

import groovy.transform.ToString
import javax.persistence.*
import javax.persistence.Version
import java.time.LocalDate
import javax.validation.constraints.*

/**
 * Quote entity — holds a price quote for a product offered to/requested from a party.
 * Used for quotation management before converting to actual transactions.
 * Tracks validity period, status, and party pricing history.
 */
@Entity
@ToString(includeNames = true)
@Table(name = "quote")
class Quote {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    @NotNull(message = "Quote date cannot be null")
    @PastOrPresent(message = "Quote date cannot be in the future")
    LocalDate quoteDate = LocalDate.now()

    @NotNull(message = "Valid until date cannot be null")
    LocalDate validUntil

    @NotNull(message = "Party must be specified")
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "party_id")
    Party party

    @NotNull(message = "Product must be specified")
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "product_id")
    Product product

    @NotNull(message = "Quote type must be specified")
    @Enumerated(EnumType.STRING)
    TransactionType quoteType  // SALE or PURCHASE

    @NotNull(message = "Quantity must be specified")
    @DecimalMin(value = "0.01", message = "Quantity must be greater than zero")
    BigDecimal quantity = 0.0

    @NotNull(message = "Rate must be specified")
    @DecimalMin(value = "0.01", message = "Rate must be greater than zero")
    BigDecimal rate = 0.0

    @DecimalMin(value = "0", message = "Amount cannot be negative")
    BigDecimal amount = 0.0

    @NotNull(message = "Quote status must be specified")
    @Enumerated(EnumType.STRING)
    QuoteStatus status = QuoteStatus.DRAFT

    @Size(max = 500, message = "Notes cannot exceed 500 characters")
    String notes

    @Size(max = 500, message = "Remarks cannot exceed 500 characters")
    String remarks

    // Links to transaction if this quote was converted to an actual transaction
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "transaction_id")
    Transaction convertedTransaction

    @Version
    Long version = 0L

    Date dateCreated = new Date()
    Date lastUpdated = new Date()

    @PrePersist
    void onPersist() {
        this.dateCreated = this.dateCreated ?: new Date()
        this.lastUpdated = new Date()
        calculateAmount()
    }

    @PreUpdate
    void onUpdate() {
        this.lastUpdated = new Date()
        calculateAmount()
    }

    /**
     * Calculate total amount from quantity and rate.
     */
    def calculateAmount() {
        this.amount = this.quantity * this.rate
        return this.amount
    }

    /**
     * Check if this quote is still valid.
     */
    boolean isValid() {
        return LocalDate.now() <= validUntil && status == QuoteStatus.ACTIVE
    }
}

/**
 * Quote status enumeration.
 */
enum QuoteStatus {
    DRAFT,      // Quote created but not yet sent to party
    ACTIVE,     // Quote sent and valid
    ACCEPTED,   // Party accepted the quote — ready to convert to transaction
    REJECTED,   // Party rejected the quote
    EXPIRED,    // Valid until date has passed
    CONVERTED   // Converted to a transaction
}
