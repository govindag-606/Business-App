package com.trading.app.dto

import jakarta.validation.constraints.*
import org.springframework.format.annotation.DateTimeFormat
import java.math.BigDecimal
import java.time.LocalDate

class ExpenseForm {

    @NotNull(message = "Expense date is required")
    @PastOrPresent(message = "Expense date cannot be in the future")
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    LocalDate expenseDate

    @NotNull(message = "Expense amount is required")
    @DecimalMin(value = "0.01", message = "Expense amount must be greater than zero")
    BigDecimal amount

    @NotBlank(message = "Expense category is required")
    String category

    @NotBlank(message = "Description is required")
    @Size(min = 3, max = 500, message = "Description must be between 3 and 500 characters")
    String description

    @Size(max = 100, message = "Paid to name cannot exceed 100 characters")
    String paidTo

    @Size(max = 100, message = "Voucher number cannot exceed 100 characters")
    String referenceNumber

    @Size(max = 500, message = "Remarks cannot exceed 500 characters")
    String remarks

    @NotNull(message = "Account is required")
    Long accountId
}
