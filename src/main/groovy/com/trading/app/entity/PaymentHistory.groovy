package com.trading.app.entity

import javax.persistence.*
import java.time.LocalDate

@Entity
class PaymentHistory {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "transaction_id")
    Transaction transaction

    BigDecimal amount = 0.0
    LocalDate paymentDate
    String paymentMode
    String referenceNumber
    String remarks

    // Cash/bank account this payment moved through. Null only for ADVANCE-mode payments
    // (no real cash moves — advance balance is just reused).
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "account_id")
    Account account

    // Simple toString for debugging
    @Override
    String toString() {
        return "PaymentHistory[id=$id, amount=$amount, date=$paymentDate, mode=$paymentMode]"
    }
}
