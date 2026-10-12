package com.trading.app.dto

import jakarta.validation.constraints.*
import org.springframework.format.annotation.DateTimeFormat
import java.time.LocalDateTime

/**
 * Form DTO for editing existing transactions.
 * Inherits the shared field surface from BaseTransactionForm (ISSUE-32 — partial unification).
 * Adds only the edit-specific fields that are not relevant to create.
 */
class TransactionEditForm extends BaseTransactionForm {

    // Not editable from the form (no date picker); populated from the existing
    // transaction on POST. Kept nullable so a missing hidden field doesn't fail validation.
    @PastOrPresent(message = "Transaction date cannot be in the future")
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    LocalDateTime transactionDate
}
