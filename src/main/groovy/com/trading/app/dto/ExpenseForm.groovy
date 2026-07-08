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
    String category = ""    // ponytail: makes Thymeleaf th:field select the "" placeholder option on initial render

    @NotBlank(message = "Description is required")
    @Size(min = 3, max = 500, message = "Description must be between 3 and 500 characters")
    String description

    @Size(max = 100, message = "Paid to name cannot exceed 100 characters")
    String paidTo

    @NotNull(message = "Account is required")
    Long accountId
}
