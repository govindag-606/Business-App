package com.trading.app.entity

import groovy.transform.ToString
import javax.persistence.*
import java.time.LocalDate

@Entity
@ToString(includeNames = true)
class Transaction {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "party_id")
    Party party

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "product_id")
    Product product

    LocalDate transactionDate = LocalDate.now()
    BigDecimal quantity = 0.0
    BigDecimal rate = 0.0
    BigDecimal amount = 0.0

    String type // "PURCHASE", "SALE"

    // Payment tracking fields
    BigDecimal paidAmount = 0.0
    BigDecimal dueAmount = 0.0
    Boolean fullyPaid = false

    String invoiceNumber
    String vehicleNumber
    String remarks

    Date dateCreated = new Date()

    def calculateAmount() {
        this.amount = this.quantity * this.rate
        this.dueAmount = this.amount - this.paidAmount
        this.fullyPaid = this.dueAmount <= 0
        return this.amount
    }

    def addPayment(BigDecimal paymentAmount) {
        this.paidAmount += paymentAmount
        this.dueAmount = this.amount - this.paidAmount
        this.fullyPaid = this.dueAmount <= 0
    }
}