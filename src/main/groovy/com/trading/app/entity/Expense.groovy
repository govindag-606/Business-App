package com.trading.app.entity

import groovy.transform.ToString
import javax.persistence.*
import java.time.LocalDate

@Entity
@ToString(includeNames = true)
class Expense {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    LocalDate expenseDate = LocalDate.now()
    BigDecimal amount = 0.0

    String category     // OWNER_DRAWING, TRANSPORT, RENT, SALARY, MISC
    String description  // mandatory: what is this expense for
    String paidTo       // optional: person / vendor who received the payment

    // Which account (cash/bank) the money was taken from. Nullable — expense
    // recorded without account tracking if left blank.
    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "account_id")
    Account account

    Date dateCreated = new Date()
}
