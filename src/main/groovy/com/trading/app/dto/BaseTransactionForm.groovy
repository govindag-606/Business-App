package com.trading.app.dto

import com.trading.app.exception.ValidationException
import jakarta.validation.constraints.*
import org.springframework.format.annotation.DateTimeFormat
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate

/**
 * Shared field surface for the create + edit transaction forms.
 * Edit form extends this and adds the `transactionDate` field.
 * Create path currently reads these fields as @RequestParam (not via DTO binding) because
 * migrating the template inputs would rename ids that the inline JS references by name.
 * See ISSUE-32 — partial unification: field definitions live here, binding duplication remains.
 */
class BaseTransactionForm {

    @NotNull(message = "Party is required")
    Long partyId

    @NotNull(message = "Product is required")
    Long productId

    @NotNull(message = "Transaction type is required")
    String type

    @NotNull(message = "Quantity is required")
    @DecimalMin(value = "0.01", message = "Quantity must be > 0")
    BigDecimal quantity

    @NotNull(message = "Rate is required")
    @DecimalMin(value = "0.01", message = "Rate must be > 0")
    BigDecimal rate

    @DecimalMin(value = "0", message = "Discount cannot be negative")
    BigDecimal discountAmount = 0.0

    // Optional payment fields
    @DecimalMin(value = "0", message = "Initial amount cannot be negative")
    @DecimalMax(value = "999999999999", message = "Initial amount is too large")
    BigDecimal initialAmount

    Long initialAccountId

    // Create form's single money input; applyPaymentSource() maps it onto the fields above / below.
    BigDecimal amountReceivedNow

    String paymentSource    // "CASH", a bank account id, or "ADVANCE"

    Boolean useAdvance = false
    BigDecimal advanceAmount = 0.0

    void applyPaymentSource() {
        useAdvance = false
        advanceAmount = 0.0
        initialAmount = 0.0
        initialAccountId = null
        BigDecimal amount = amountReceivedNow?.setScale(2, RoundingMode.HALF_UP)
        if (!amount) return
        if (amount < 0) throw new ValidationException("Amount received cannot be negative")
        String source = paymentSource?.trim()
        if (!source) throw new ValidationException("Select the source of the amount received")
        if (source == "ADVANCE") {
            useAdvance = true
            advanceAmount = amount
            return
        }
        if (source != "CASH" && !source.isLong()) throw new ValidationException("Invalid payment source")
        initialAmount = amount
        initialAccountId = source == "CASH" ? null : source.toLong()    // null = default cash account
    }

    // Optional metadata fields
    @Size(max = 50, message = "Invoice number cannot exceed 50 characters")
    String invoiceNumber

    @Size(max = 50, message = "Vehicle number cannot exceed 50 characters")
    String vehicleNumber

    @Size(max = 500, message = "Remarks cannot exceed 500 characters")
    String remarks

    @Size(max = 600, message = "Shipping address cannot exceed 600 characters")
    String shippingAddress

    @Size(max = 600, message = "Dispatch address cannot exceed 600 characters")
    String dispatchFrom

    @Size(max = 100, message = "Payment terms cannot exceed 100 characters")
    String paymentTerms

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    LocalDate dueDate

    @Size(max = 20, message = "E-way bill number cannot exceed 20 characters")
    String ewayBillNumber

    // Walk-in customer fields. customerName is required but may be the typed walk-in text OR a
    // snapshot of the chosen party's name (the controller fills it in on save).
    // customerPhone is only meaningful for walk-in sales.
    @Size(max = 200, message = "Customer name cannot exceed 200 characters")
    String customerName

    @Size(max = 20, message = "Customer phone cannot exceed 20 characters")
    String customerPhone
}
