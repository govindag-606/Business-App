package com.trading.app.dto

import jakarta.validation.constraints.*
import org.springframework.format.annotation.DateTimeFormat
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * Form DTO for editing existing transactions.
 * Consolidates 7 scattered @RequestParam into a single data transfer object
 * to enable proper form binding, declarative validation, and error handling.
 */
class TransactionEditForm {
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

    // Not editable from the form (no date picker); populated from the existing
    // transaction on POST. Kept nullable so a missing hidden field doesn't fail validation.
    @PastOrPresent(message = "Transaction date cannot be in the future")
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    LocalDateTime transactionDate

    // Optional payment fields
    @DecimalMin(value = "0", message = "Initial amount cannot be negative")
    @DecimalMax(value = "999999999999", message = "Initial amount is too large")
    BigDecimal initialAmount

    // Cash/bank account for the initial payment; null → default cash account.
    Long initialAccountId

    Boolean useAdvanceEdit = false

    @DecimalMin(value = "0", message = "Advance amount cannot be negative")
    @DecimalMax(value = "999999999999", message = "Advance amount is too large")
    BigDecimal advanceAmountEdit

    // Optional metadata fields
    @Size(max = 50, message = "Invoice number cannot exceed 50 characters")
    String invoiceNumber

    @Size(max = 50, message = "Vehicle number cannot exceed 50 characters")
    String vehicleNumber

    @Size(max = 500, message = "Remarks cannot exceed 500 characters")
    String remarks

    @Size(max = 1000, message = "Notes cannot exceed 1000 characters")
    String notes
}
