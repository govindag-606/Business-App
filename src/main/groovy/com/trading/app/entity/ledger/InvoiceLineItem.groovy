package com.trading.app.entity.ledger

import com.trading.app.entity.Product
import jakarta.persistence.*
import jakarta.validation.constraints.*
import org.hibernate.annotations.TenantId
import org.springframework.format.annotation.DateTimeFormat
import java.math.RoundingMode

@Entity
@Table(name = "invoice_line_item")
class InvoiceLineItem {

    @TenantId
    @Column(name = "owner_user_id")
    Long ownerUserId

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "transaction_id", nullable = false)
    Transaction transaction  // Parent invoice (Transaction = invoice header)

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "product_id", nullable = false)
    Product product

    @DecimalMin(value = "0.01", message = "Quantity must be greater than zero")
    @DecimalMax(value = "999999999", message = "Quantity cannot exceed 999,999,999")
    BigDecimal quantity = 0.0G

    @DecimalMin(value = "0.01", message = "Rate must be greater than zero")
    @DecimalMax(value = "999999999", message = "Rate cannot exceed 999,999,999")
    BigDecimal rate = 0.0G

    // Line-level discount (₹ amount, not percentage). Applied before tax.
    @DecimalMin(value = "0", message = "Discount cannot be negative")
    BigDecimal discountAmount = 0.0G

    // HSN code snapshot (copied from product at creation; unchanged if product HSN changes later)
    @Column(length = 8)
    String hsnCode

    // GST info (snapshot from product at creation)
    @DecimalMin(value = "0", message = "GST rate cannot be negative")
    @DecimalMax(value = "100", message = "GST rate cannot exceed 100")
    BigDecimal gstRate = 0.0G

    // GST breakdown (snapshot at creation for audit trail)
    @DecimalMin(value = "0")
    BigDecimal sgstPercent = 0.0G
    @DecimalMin(value = "0")
    BigDecimal cgstPercent = 0.0G
    @DecimalMin(value = "0")
    BigDecimal igstPercent = 0.0G

    // Calculated: quantity * rate - discount
    BigDecimal lineAmount = 0.0G

    // Calculated: lineAmount * gstRate / 100
    BigDecimal gstAmount = 0.0G

    // Calculated: lineAmount * sgstPercent / 100
    BigDecimal sgstAmount = 0.0G

    // Calculated: lineAmount * cgstPercent / 100
    BigDecimal cgstAmount = 0.0G

    // Calculated: lineAmount * igstPercent / 100
    BigDecimal igstAmount = 0.0G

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
        calculateLineAmounts()
    }

    @PreUpdate
    void onUpdate() {
        this.lastUpdated = new Date()
        calculateLineAmounts()
    }

    /** Recalculate all line-level amounts: lineAmount, and GST components. */
    void calculateLineAmounts() {
        // Base line amount: qty * rate - discount (with rounding)
        this.lineAmount = ((quantity ?: 0.0G) * (rate ?: 0.0G) - (discountAmount ?: 0.0G)).setScale(2, RoundingMode.HALF_UP)
        if (this.lineAmount < 0.0G) this.lineAmount = 0.0G

        // Total GST (sum of SGST+CGST or IGST)
        BigDecimal totalGstRate = ((sgstPercent ?: 0.0G) + (cgstPercent ?: 0.0G) + (igstPercent ?: 0.0G)).setScale(2, RoundingMode.HALF_UP)
        this.gstAmount = (lineAmount * totalGstRate / 100).setScale(2, RoundingMode.HALF_UP)

        // Individual GST components
        this.sgstAmount = (lineAmount * (sgstPercent ?: 0.0G) / 100).setScale(2, RoundingMode.HALF_UP)
        this.cgstAmount = (lineAmount * (cgstPercent ?: 0.0G) / 100).setScale(2, RoundingMode.HALF_UP)
        this.igstAmount = (lineAmount * (igstPercent ?: 0.0G) / 100).setScale(2, RoundingMode.HALF_UP)
    }

    /** Total amount for this line including GST: lineAmount + gstAmount */
    BigDecimal getLineTotal() {
        return ((lineAmount ?: 0.0G) + (gstAmount ?: 0.0G)).setScale(2, RoundingMode.HALF_UP)
    }
}
