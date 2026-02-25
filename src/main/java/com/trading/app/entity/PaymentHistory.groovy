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

    // Simple toString for debugging
    @Override
    String toString() {
        return "PaymentHistory[id=$id, amount=$amount, date=$paymentDate, mode=$paymentMode]"
    }
}
