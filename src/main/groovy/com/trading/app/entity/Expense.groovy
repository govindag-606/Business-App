package com.trading.app.entity

import groovy.transform.ToString
import javax.persistence.*
import java.time.LocalDate
import javax.validation.constraints.*

@Entity
@ToString(includeNames = true)
class Expense {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    @NotNull(message = "Expense date cannot be null")
    @PastOrPresent(message = "Expense date cannot be in the future")
    LocalDate expenseDate = LocalDate.now()

    @NotNull(message = "Expense amount cannot be null")
    @DecimalMin(value = "0.01", message = "Expense amount must be greater than zero")
    BigDecimal amount = 0.0

    @NotBlank(message = "Expense category must be specified")
    @Pattern(regexp = "^(OWNER_DRAWING|TRANSPORT|RENT|SALARY|MISC)$",
             message = "Category must be OWNER_DRAWING, TRANSPORT, RENT, SALARY, or MISC")
    String category     // OWNER_DRAWING, TRANSPORT, RENT, SALARY, MISC

    @NotBlank(message = "Expense description cannot be blank")
    @Size(min = 3, max = 500, message = "Description must be between 3 and 500 characters")
    String description  // mandatory: what is this expense for

    @Size(max = 100, message = "Paid to name cannot exceed 100 characters")
    String paidTo       // optional: person / vendor who received the payment

    // Which account (cash/bank) the money was taken from. Nullable — expense
    // recorded without account tracking if left blank.
    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "account_id")
    Account account

    Date dateCreated = new Date()
}
