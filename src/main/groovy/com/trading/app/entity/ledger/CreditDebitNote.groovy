package com.trading.app.entity.ledger

import com.trading.app.entity.party.Party
import groovy.transform.ToString
import org.hibernate.annotations.TenantId
import org.springframework.format.annotation.DateTimeFormat
import jakarta.persistence.*
import jakarta.validation.constraints.*
import java.time.LocalDate

/**
 * L46c (owner-approved 2026-12-30): Credit and Debit Notes.
 * Separate numbering from invoices (CN-xxxx / DN-xxxx) but every note references
 * the original invoice (originalTransactionId) so audit can walk back to it.
 */
@Entity
@ToString(includeNames = true)
@Table(name = "credit_debit_note")
class CreditDebitNote {

    @TenantId
    @Column(name = "firm_id")
    Long firmId

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    @NotNull(message = "Note type is required")
    @Enumerated(EnumType.STRING)
    @Column(name = "note_type", nullable = false, length = 10)
    NoteType noteType

    @NotBlank(message = "Note number is required")
    @Size(max = 32)
    @Column(name = "note_number", nullable = false, length = 32)
    String noteNumber

    @Column(name = "original_transaction_id")
    Long originalTransactionId

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "party_id")
    Party party

    @NotNull(message = "Note date is required")
    @PastOrPresent(message = "Note date cannot be in the future")
    @Column(name = "note_date", nullable = false)
    LocalDate noteDate = LocalDate.now()

    @NotNull(message = "Amount is required")
    @DecimalMin(value = "0.01", message = "Amount must be greater than zero")
    @Column(nullable = false, precision = 18, scale = 2)
    BigDecimal amount = 0.0

    // Parts of amount, worked out from the bill when the note is made. Notes made before 2027 carry 0.
    @Column(name = "gst_amount", nullable = false)
    BigDecimal gstAmount = 0.0

    @Column(name = "round_off", nullable = false)
    BigDecimal roundOff = 0.0

    /** Goods that came back from the customer or went back to the supplier; 0 = only the price was corrected. */
    @DecimalMin(value = "0", message = "Returned quantity cannot be negative")
    @Column(nullable = false)
    BigDecimal quantity = 0.0

    @NotBlank(message = "Reason is required")
    @Size(min = 3, max = 500)
    @Column(nullable = false, length = 500)
    String reason

    @Size(max = 10)
    @Column(name = "financial_year", length = 10)
    String financialYear

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    @Temporal(TemporalType.TIMESTAMP)
    @Column(name = "date_created")
    Date dateCreated = new Date()

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    @Temporal(TemporalType.TIMESTAMP)
    @Column(name = "last_updated")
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
