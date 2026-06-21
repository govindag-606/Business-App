package com.trading.app.entity


import javax.persistence.*
import javax.persistence.Version
import org.hibernate.annotations.Formula
import java.time.LocalDate
import com.trading.app.entity.TransactionCategory
import javax.validation.constraints.*

@Entity
@Table(name = "transaction")
class Transaction {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    @NotNull(message = "Party must be selected")
    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "party_id")
    Party party

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "product_id")
    Product product

    @NotNull(message = "Transaction date cannot be null")
    @PastOrPresent(message = "Transaction date cannot be in the future")
    LocalDate transactionDate = LocalDate.now()

    @DecimalMin(value = "0.01", message = "Quantity must be greater than zero")
    BigDecimal quantity = 0.0

    @DecimalMin(value = "0.01", message = "Rate must be greater than zero")
    BigDecimal rate = 0.0

    @DecimalMin(value = "0", message = "Amount cannot be negative")
    BigDecimal amount = 0.0

    @NotNull(message = "Transaction type must be specified")
    @Enumerated(EnumType.STRING)
    TransactionType type

    @NotNull(message = "Transaction category must be specified")
    @Enumerated(EnumType.STRING)
    TransactionCategory transactionCategory = TransactionCategory.STOCK

    @NotNull(message = "Transaction status must be specified")
    @Enumerated(EnumType.STRING)
    TransactionStatus status = TransactionStatus.ACTIVE

    // Computed field: derives paidAmount from paymentHistory collection
    // Using @Formula to prevent stale-data bugs from cached values
    @Formula("(SELECT COALESCE(SUM(ph.amount), 0) FROM payment_history ph WHERE ph.transaction_id = id)")
    BigDecimal paidAmount = 0.0

    // Computed field: dueAmount = amount - paidAmount (amount - SUM of paymentHistory)
    @Formula("CASE WHEN amount - (SELECT COALESCE(SUM(ph.amount), 0) FROM payment_history ph WHERE ph.transaction_id = id) < 0 THEN 0 ELSE amount - (SELECT COALESCE(SUM(ph.amount), 0) FROM payment_history ph WHERE ph.transaction_id = id) END")
    BigDecimal dueAmount = 0.0

    @Transient
    Boolean fullyPaid = false  // Computed property: true if dueAmount <= 0

    @Size(max = 50, message = "Invoice number cannot exceed 50 characters")
    String invoiceNumber

    @Size(max = 50, message = "Vehicle number cannot exceed 50 characters")
    String vehicleNumber

    @Size(max = 500, message = "Remarks cannot exceed 500 characters")
    String remarks
    @Version Long version = 0L
    Date dateCreated = new Date()
    Date lastUpdated = new Date()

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

    @PrePersist
    private void onPersist() {
        this.dateCreated = this.dateCreated ?: new Date()
        this.lastUpdated = new Date()
        calculateAmount()
        updatePaymentState()
        validateAllSemanticConstraints()
    }

    @PreUpdate
    private void onUpdate() {
        this.lastUpdated = new Date()
        calculateAmount()
        updatePaymentState()
        validateAllSemanticConstraints()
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

/**
 * Fix #34: Validate semantic constraints for CASH_ONLY transactions.
 * CASH_ONLY transactions must NOT have a product (no inventory movement).
 * If product exists, transactionCategory must not be CASH_ONLY.
 *
 * @throws IllegalStateException if constraints are violated
 */
def validateCashOnlyConstraints() {
    if (this.transactionCategory == TransactionCategory.CASH_ONLY) {
        if (this.product != null) {
            throw new IllegalStateException(
                "CASH_ONLY transactions must not have a product. " +
                "Transaction ${this.id} has product ${this.product.name} but category is CASH_ONLY."
            )
        }
    } else {
        // Non-CASH_ONLY transactions should not have null product
        // (though some legacy data might have this)
    }
}

/**
 * Fix #35: Validate party type constraints.
 * PURCHASE transactions require party.type to be SUPPLIER or BOTH.
 * SALE transactions require party.type to be BUYER or BOTH.
 *
 * @throws IllegalStateException if party type is invalid for transaction type
 */
def validatePartyTypeConstraints() {
    if (this.type == TransactionType.PURCHASE) {
        if (this.party?.type == PartyType.BUYER) {
            throw new IllegalStateException(
                "PURCHASE transactions require party to be SUPPLIER or BOTH. " +
                "Party '${this.party.name}' is BUYER."
            )
        }
    } else if (this.type == TransactionType.SALE) {
        if (this.party?.type == PartyType.SUPPLIER) {
            throw new IllegalStateException(
                "SALE transactions require party to be BUYER or BOTH. " +
                "Party '${this.party.name}' is SUPPLIER."
            )
        }
    }
}

/**
 * Fix #36: Validate status constraints.
 * Only ACTIVE status is valid for new transactions.
 * REVERSED and CANCELLED are for soft-delete only (set via reverseTransaction/cancelTransaction).
 * On updates, allow REVERSED/CANCELLED for soft-delete operations.
 *
 * @throws IllegalStateException if status is invalid
 */
def validateStatusConstraints() {
    if (this.status == null) {
        throw new IllegalStateException("Transaction status cannot be null")
    }
    // Only enforce ACTIVE constraint on NEW transactions (id == null)
    // Updates may change status to REVERSED/CANCELLED for soft-delete
    if (this.id == null && this.status != TransactionStatus.ACTIVE) {
        throw new IllegalStateException(
            "Invalid transaction status: $status. " +
            "Only ACTIVE status is valid for regular operations. " +
            "Use reverseTransaction() or cancelTransaction() for soft-deletes."
        )
    }
}

/**
 * Fix #37: Validate all semantic constraints together.
 * Called before save to ensure transaction integrity.
 */
def validateAllSemanticConstraints() {
    validateCashOnlyConstraints()
    validatePartyTypeConstraints()
    validateStatusConstraints()
}

}