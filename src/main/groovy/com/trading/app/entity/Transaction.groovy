package com.trading.app.entity


import javax.persistence.*
import javax.persistence.Version
import java.time.LocalDate
import com.trading.app.entity.TransactionCategory

@Entity
class Transaction {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "party_id")
    Party party

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "product_id")
    Product product

    LocalDate transactionDate = LocalDate.now()
    BigDecimal quantity = 0.0
    BigDecimal rate = 0.0
    BigDecimal amount = 0.0
    String type // "PURCHASE", "SALE"

    @Enumerated(EnumType.STRING)
    TransactionCategory transactionCategory = TransactionCategory.STOCK

    BigDecimal paidAmount = 0.0
    BigDecimal dueAmount = 0.0
    Boolean fullyPaid = false

    String invoiceNumber
    String vehicleNumber
    String remarks
    @Version Long version = 0L
    Date dateCreated = new Date()

    @OneToMany(mappedBy = "transaction", cascade = [CascadeType.ALL], fetch = FetchType.LAZY, orphanRemoval = true)
    List<PaymentHistory> paymentHistory = []

    // ===== SIMPLIFIED CALCULATION METHODS =====

    def calculateAmount() {
        this.amount = this.quantity * this.rate
        this.dueAmount = this.amount - (this.paidAmount ?: 0.0)
        this.fullyPaid = this.dueAmount <= 0
        return this.amount
    }


    // ===== SIMPLE PAYMENT MANAGEMENT =====


    def clearPaymentHistory() {
        if (this.paymentHistory != null) {
            this.paymentHistory.clear()
        }
        this.paidAmount = 0.0
        updatePaymentState()
    }

    // Add this to ensure it's called before any save
    @PrePersist
    @PreUpdate
    private void beforeSave() {
        calculateAmount()
        updatePaymentState()  // ADD THIS LINE
    }

    // ===== CENTRALIZED PAYMENT CALCULATION =====
def updatePaymentState() {
    this.calculatePaidAmount() // This should sum ALL payments (initial + advance)
    this.dueAmount = this.amount - this.paidAmount
    this.fullyPaid = this.dueAmount <= 0
}

def calculatePaidAmount() {
    if (this.paymentHistory == null || this.paymentHistory.empty) {
        this.paidAmount = 0.0
    } else {
        // Sum ALL payments regardless of type
        this.paidAmount = this.paymentHistory.sum { it.amount } ?: 0.0
    }
    return this.paidAmount
}

}