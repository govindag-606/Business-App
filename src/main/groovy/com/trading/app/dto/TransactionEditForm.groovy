package com.trading.app.dto

import jakarta.validation.constraints.*
import org.springframework.format.annotation.DateTimeFormat
import java.time.LocalDate

/**
 * Form DTO for editing existing transactions.
 * Inherits the shared field surface from BaseTransactionForm (ISSUE-32 — partial unification).
 * Adds only the edit-specific fields that are not relevant to create.
 */
class TransactionEditForm extends BaseTransactionForm {

    // Nullable: a blank value keeps the transaction's existing date.
    @PastOrPresent(message = "Transaction date cannot be in the future")
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    LocalDate transactionDate
}
