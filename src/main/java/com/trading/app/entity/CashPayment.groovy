package com.trading.app.entity

import groovy.transform.ToString
import javax.persistence.*
import java.time.LocalDate

@Entity
@ToString(includeNames = true)
class CashPayment {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "party_id")
    Party party

    LocalDate paymentDate = LocalDate.now()
    BigDecimal amount = 0.0
    String description
    String paymentMode = "CASH" // CASH, CHEQUE, ONLINE

    @Enumerated(EnumType.STRING)
    PaymentType type // RECEIVED, PAID

    String referenceNumber
    String remarks

    Date dateCreated = new Date()
}

enum PaymentType {
    RECEIVED, // When buyer pays us for credit
    PAID      // When we pay supplier for credit
}