package com.trading.app.entity


import jakarta.persistence.*
import org.springframework.format.annotation.DateTimeFormat
import jakarta.persistence.Version
import org.hibernate.annotations.Formula
import org.hibernate.annotations.TenantId
import java.time.LocalDate
import java.time.LocalDateTime
import com.trading.app.entity.TransactionCategory
import jakarta.validation.constraints.*

@Entity
@Table(name = "transaction")
class Transaction {

    @TenantId
    @Column(name = "owner_user_id")
    Long ownerUserId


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
    LocalDateTime transactionDate = LocalDateTime.now()

    @DecimalMin(value = "0.01", message = "Quantity must be greater than zero")
    @DecimalMax(value = "999999999", message = "Quantity cannot exceed 999,999,999")
    BigDecimal quantity = 0.0

    @DecimalMin(value = "0.01", message = "Rate must be greater than zero")
    @DecimalMax(value = "999999999", message = "Rate cannot exceed 999,999,999")
    BigDecimal rate = 0.0

    @DecimalMin(value = "0", message = "Amount cannot be negative")
    @DecimalMax(value = "999999999999", message = "Amount cannot exceed 999,999,999,999")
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

    // SQL-derived via @Formula — Hibernate computes once per load, eager-resolved as a scalar column
    // (works with spring.jpa.open-in-view=false). In-memory mutations of paymentHistory need
    // updatePaymentState() to refresh the cached values; loaded entities are always fresh.
    @Formula("(SELECT COALESCE(SUM(ph.amount), 0) FROM payment_history ph WHERE ph.transaction_id = id)")
    BigDecimal paidAmount = 0.0

    @Formula("CASE WHEN amount - (SELECT COALESCE(SUM(ph.amount), 0) FROM payment_history ph WHERE ph.transaction_id = id) < 0 THEN 0 ELSE amount - (SELECT COALESCE(SUM(ph.amount), 0) FROM payment_history ph WHERE ph.transaction_id = id) END")
    BigDecimal dueAmount = 0.0

    // initialPayment is a transient form-input carrier: controller sets it, TransactionService materializes it
    // as a PaymentHistory row, then it stays 0. Not persisted; never reads back as state.
    @Transient
    BigDecimal initialPayment = 0.0

    @Size(max = 50, message = "Invoice number cannot exceed 50 characters")
    String invoiceNumber

    @Size(max = 50, message = "Vehicle number cannot exceed 50 characters")
    String vehicleNumber

    @Size(max = 500, message = "Remarks cannot exceed 500 characters")
    String remarks

    @Size(max = 1000, message = "Notes cannot exceed 1000 characters")
    String notes

    @Temporal(TemporalType.TIMESTAMP)
    Date notesUpdatedAt

    // For reversals: links to the original transaction this reverses
    // E.g., if original was PURCHASE type, reversal is SALE type with linkedToId=originalId
    // Nullable; only set for reversal entries
    @Column(name = "linked_to_id")
    Long linkedToId

    @Version Long version = 0L
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    @Temporal(TemporalType.TIMESTAMP)
    Date dateCreated = new Date()
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    @Temporal(TemporalType.TIMESTAMP)
    Date lastUpdated = new Date()

    @OneToMany(mappedBy = "transaction", cascade = [CascadeType.ALL], fetch = FetchType.LAZY, orphanRemoval = true)
    List<PaymentHistory> paymentHistory = []

    // ===== AMOUNT + COMPUTED PAYMENT STATE =====

    def calculateAmount() {
        this.amount = this.quantity * this.rate
        return this.amount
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

    /** Refresh paidAmount/dueAmount from the in-memory paymentHistory collection. Required after
     *  any mutation of paymentHistory within an open session; loaded entities are already fresh
     *  via the @Formula columns. */
    def updatePaymentState() {
        this.paidAmount = this.paymentHistory?.sum { it.amount } ?: 0.0G
        BigDecimal due = (this.amount ?: 0.0G) - this.paidAmount
        this.dueAmount = due < 0 ? 0.0G : due
    }

/**
 * Real cash paid against this transaction — excludes ADVANCE-mode entries
 * (those reuse advance balance already counted as cash elsewhere).
 * Use this for cash-flow reports; use paidAmount for "is this txn fully paid".
 */
BigDecimal realCashPaid() {
    this.paymentHistory.findAll { it.paymentMode != PaymentMode.ADVANCE }.sum { it.amount } ?: 0.0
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

// ===== PAYMENT HISTORY ENCAPSULATION (Hide Demeter chains) =====

List<PaymentHistory> getAdvancePayments() {
    this.paymentHistory?.findAll { it.paymentMode == PaymentMode.ADVANCE } ?: []
}

void clearAdvancePayments() {
    this.paymentHistory?.removeIf { it.paymentMode == PaymentMode.ADVANCE }
}

BigDecimal getInitialPaymentAmount() {
    def initialPayments = this.paymentHistory?.findAll { it.paymentMode == PaymentMode.CASH &&
                                                           it.remarks?.contains("Initial") } ?: []
    initialPayments.sum { it.amount } ?: 0.0
}

Account getInitialPaymentAccount() {
    def initialPayments = this.paymentHistory?.findAll { it.paymentMode == PaymentMode.CASH &&
                                                           it.remarks?.contains("Initial") } ?: []
    initialPayments.size() > 0 ? initialPayments[0].account : null
}

}