package com.trading.app.entity.ledger

import com.trading.app.entity.MoneyMovement
import com.trading.app.entity.Product
import com.trading.app.entity.account.Account
import com.trading.app.entity.party.Party
import com.trading.app.entity.party.PartyType
import jakarta.persistence.*
import org.springframework.format.annotation.DateTimeFormat
import org.hibernate.annotations.Formula
import org.slf4j.LoggerFactory
import org.slf4j.Logger
import java.time.LocalDate
import java.time.LocalDateTime
import jakarta.validation.constraints.*

@Entity
@Table(name = "transaction")
class Transaction extends MoneyMovement {

    private static final Logger logger = LoggerFactory.getLogger(Transaction.class)

    @NotNull(message = "Party must be selected")
    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "party_id")
    Party party

    // Customer name as it should appear on the receipt. For a regular party this is a snapshot of
    // party.name at save time (so later party-rename does not change old invoices — correct GST/
    // legal behavior). For a walk-in sale this is the typed-in name; the FK still points at the
    // firm's internal walk-in party so existing party-scoped code paths do not branch.
    @NotBlank(message = "Customer name is required")
    @Size(max = 200, message = "Customer name cannot exceed 200 characters")
    @Column(name = "customer_name", nullable = false, length = 200)
    String customerName

    // Optional phone for walk-in receipts; ignored for regular party transactions.
    @Size(max = 20, message = "Customer phone cannot exceed 20 characters")
    @Column(name = "customer_phone", length = 20)
    String customerPhone

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "product_id")
    Product product  // Nullable for CASH_ONLY transactions (no product, just payment)

    @NotNull(message = "Transaction date cannot be null")
    @PastOrPresent(message = "Transaction date cannot be in the future")
    LocalDateTime transactionDate = LocalDateTime.now()

    @DecimalMin(value = "0.01", message = "Quantity must be greater than zero")
    @DecimalMax(value = "999999999", message = "Quantity cannot exceed 999,999,999")
    BigDecimal quantity = 0.0

    @DecimalMin(value = "0.01", message = "Rate must be greater than zero")
    @DecimalMax(value = "999999999", message = "Rate cannot exceed 999,999,999")
    BigDecimal rate = 0.0

    // Line-level fixed-amount discount (₹), applied before tax. Percentage discount is a
    // UI-only convenience — the amount is what gets persisted. amount = qty*rate - discountAmount.
    @DecimalMin(value = "0", message = "Discount cannot be negative")
    BigDecimal discountAmount = 0.0

    // Single-line GST amount in ₹ (post-discount). For multi-line invoices this stays 0 and
    // GST comes from InvoiceLineItem.gstAmount per line. Allows single-line invoices to carry
    // GST without forcing users through the multi-line flow. amount = qty*rate - discount + gstAmount + roundOff.
    @DecimalMin(value = "0", message = "GST amount cannot be negative")
    BigDecimal gstAmount = 0.0

    // Paise added (+) or taken off (−) so that a sale is a whole number of rupees, as the invoice prints it.
    // Included in amount. 0 on purchases (the supplier's figure counts) and on imported bills; empty on bills saved before V12.
    BigDecimal roundOff = 0.0

    /** Set by bill import: the total on the imported bill counts, so nothing is rounded. */
    @Transient
    boolean keepPaise = false

    @NotNull(message = "Transaction type must be specified")
    @Enumerated(EnumType.STRING)
    TransactionType type

    @NotNull(message = "Transaction category must be specified")
    @Enumerated(EnumType.STRING)
    TransactionCategory transactionCategory = TransactionCategory.STOCK

// SQL-derived via @Formula — Hibernate computes once per load, eager-resolved as a scalar column
    // (works with spring.jpa.open-in-view=false). In-memory mutations of paymentHistory need
    // updatePaymentState() to refresh the cached values; loaded entities are always fresh.
    @Formula("(SELECT COALESCE(SUM(ph.amount), 0) FROM payment_history ph WHERE ph.transaction_id = id)")
    BigDecimal paidAmount = 0.0

    // Credit/debit notes given on this bill: that much of it will never be paid.
    @Formula("(SELECT COALESCE(SUM(n.amount), 0) FROM credit_debit_note n WHERE n.original_transaction_id = id)")
    BigDecimal notedAmount = 0.0

    @Formula("GREATEST(0, amount - (SELECT COALESCE(SUM(ph.amount), 0) FROM payment_history ph WHERE ph.transaction_id = id) - (SELECT COALESCE(SUM(n.amount), 0) FROM credit_debit_note n WHERE n.original_transaction_id = id))")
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

    // Address snapshots for the invoice — copied at creation so later edits to
    // the party/firm/address book never change already-issued invoices.
    @Size(max = 600, message = "Shipping address cannot exceed 600 characters")
    @Column(length = 600)
    String shippingAddress

    @Size(max = 600, message = "Dispatch address cannot exceed 600 characters")
    @Column(length = 600)
    String dispatchFrom

    @Size(max = 1000, message = "Notes cannot exceed 1000 characters")
    String notes

    @Temporal(TemporalType.TIMESTAMP)
    Date notesUpdatedAt

    @Size(max = 100, message = "Payment terms cannot exceed 100 characters")
    @Column(length = 100)
    String paymentTerms

    LocalDate dueDate

    @Size(max = 20, message = "E-way bill number cannot exceed 20 characters")
    @Column(length = 20)
    String ewayBillNumber

    // Financial year closing: marks which FY this txn belongs to (e.g. "2024-25")
    // Set automatically when transaction is created from transactionDate (FY 1 April – 31 March)
    @Size(max = 10, message = "Financial year cannot exceed 10 characters")
    String financialYear  // e.g. "2024-25"

    // Monotonic per-(tenant, FY) sequence allocated at create time by InvoiceSequenceService.
    // Rendered on invoices as {financialYear}/{fySequence}. Immutable; gaps allowed on failed inserts.
    @Column(name = "fy_sequence")
    Long fySequence

    // Timestamp when this transaction was locked (financial year was closed).
    // Null = transaction is active/editable. Non-null = locked (read-only, can only add adjustments).
    @Temporal(TemporalType.TIMESTAMP)
    Date closedAt

    // Cancelled: the bill keeps its number, quantity and rate for the record, its amount is 0 and its vouchers are reversed.
    @Temporal(TemporalType.TIMESTAMP)
    Date cancelledAt

    @OneToMany(mappedBy = "transaction", cascade = [CascadeType.ALL], fetch = FetchType.LAZY, orphanRemoval = true)
    Set<PaymentHistory> paymentHistory = new LinkedHashSet<>()

    // Multi-line invoice support (future-proof). Empty = single-line mode (use product/quantity/rate).
    // When populated, represents multiple product lines on one invoice.
    @OneToMany(mappedBy = "transaction", cascade = [CascadeType.ALL], fetch = FetchType.LAZY, orphanRemoval = true)
    List<InvoiceLineItem> lineItems = []

    // ===== AMOUNT + COMPUTED PAYMENT STATE =====

    /**
     * The one place single-line GST and round-off are set: product's HSN rate × (qty × rate − discount), 2 dp.
     * Called explicitly at create and edit (never from @PreUpdate, so a later product-rate change
     * does not silently rewrite an old invoice). Multi-line and product-less rows carry 0 here.
     */
    void applyProductGst() {
        this.roundOff = 0.0G
        if (this.lineItems?.size() > 0 || this.product == null) {
            this.gstAmount = 0.0G
            return
        }
        BigDecimal taxable = ((this.quantity ?: 0.0G) * (this.rate ?: 0.0G) - (this.discountAmount ?: 0.0G)).max(0.0G)
        this.gstAmount = com.trading.app.service.GstCalculator.calculateGstAmount(taxable, this.product.gstRate)
        if (this.type == TransactionType.SALE && !this.keepPaise) {
            BigDecimal exact = (taxable + this.gstAmount).setScale(2, java.math.RoundingMode.HALF_UP)
            BigDecimal rupees = exact.setScale(0, java.math.RoundingMode.HALF_UP)
            if (rupees.signum() > 0) this.roundOff = rupees - exact      // a bill below 50 paise stays as it is
        }
    }

    /** The GST of this bill in %, when the product has another rate today; null when the bill agrees with it. */
    BigDecimal gstRateUnlikeProduct() {
        if (this.product == null || this.cancelledAt != null) return null
        BigDecimal taxable = ((this.quantity ?: 0.0G) * (this.rate ?: 0.0G) - (this.discountAmount ?: 0.0G)).max(0.0G), gst = this.gstAmount ?: 0.0G
        if (taxable.signum() == 0 || (com.trading.app.service.GstCalculator.calculateGstAmount(taxable, this.product.gstRate) - gst).abs() <= 0.01G) return null
        return new BigDecimal((gst * 100.0G).divide(taxable, 2, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString())
    }

    /** The number of this bill on every page and on the print: the typed one, else the app's own for a sale. A purchase has only the supplier's number. */
    @Transient
    String getBillNumber() {
        if (this.invoiceNumber?.trim()) return this.invoiceNumber.trim()
        if (this.type != TransactionType.SALE || this.fySequence == null) return null
        return "${this.financialYear ?: com.trading.app.util.FinancialYears.labelOf(this.transactionDate.toLocalDate())}/${this.fySequence}"
    }

    /** Only a cancelled bill is worth nothing. */
    @Override
    boolean isWorthSomething() { cancelledAt != null || super.isWorthSomething() }

    def calculateAmount() {
        if (this.cancelledAt != null) return this.amount = 0.0G
        if (this.lineItems?.size() > 0) {
            // Multi-line mode: sum all line totals (line amount + GST per line) with proper rounding
            this.amount = (this.lineItems.sum { (it.lineAmount ?: 0.0G) + (it.gstAmount ?: 0.0G) } ?: 0.0G).setScale(2, java.math.RoundingMode.HALF_UP)
        } else {
            // Single-line mode: base (qty*rate - discount) + GST amount. Backward compat with
            // old product/quantity/rate fields. GST defaults to 0; set explicitly on the form.
            BigDecimal base = ((this.quantity ?: 0.0G) * (this.rate ?: 0.0G) - (this.discountAmount ?: 0.0G))
            this.amount = (base + (this.gstAmount ?: 0.0G) + (this.roundOff ?: 0.0G)).setScale(2, java.math.RoundingMode.HALF_UP)
        }
        if (this.amount < 0) this.amount = 0.0G
        return this.amount
    }

    @PrePersist
    private void onPersist() {
        this.dateCreated = this.dateCreated ?: new Date()
        this.lastUpdated = new Date()
        // Final safety net before bean-validation runs: customerName is NOT NULL on the entity,
        // controllers snapshot it from party.name (regular) or the typed walk-in text, and
        // TransactionService.createTransaction also sets it. Callers that build a Transaction and
        // save it directly via the repository still get a sane default from the bound party.
        if (!this.customerName?.trim() && this.party?.name) {
            this.customerName = this.party.name
        }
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
        validateClosedAtImmutable()  // Prevent modification of closedAt once set
    }

    /**
     * Blocks any UPDATE on a transaction whose FY is closed. The bulk-UPDATE close path in
     * FinancialYearService bypasses @PreUpdate (JPQL), so sealing the row via @PreUpdate here
     * is safe: initial close doesn't trip, every subsequent entity-based save does.
     * Service-layer `validateNotClosed` catches these earlier with better messages; this is
     * the backstop for any code path that skips the service.
     */
    private void validateClosedAtImmutable() {
        if (this.closedAt != null && this.id != null) {
            logger.warn("SECURITY: Attempt to update locked transaction ${this.invoiceNumber} (FY ${this.financialYear}) blocked at entity level.")
            throw new IllegalStateException(
                "Cannot modify locked transaction '${this.invoiceNumber ?: this.id}' — financial year ${this.financialYear} is closed. " +
                "Post an adjustment entry instead."
            )
        }
    }

    /** Refresh paidAmount/dueAmount from the in-memory paymentHistory collection. Required after
     *  any mutation of paymentHistory within an open session; loaded entities are already fresh
     *  via the @Formula columns. */
    def updatePaymentState() {
        this.paidAmount = this.paymentHistory?.sum { it.amount } ?: 0.0G
        BigDecimal due = (this.amount ?: 0.0G) - this.paidAmount - (this.notedAmount ?: 0.0G)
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
    if (this.party?.type == PartyType.PROPRIETOR) {
        throw new IllegalStateException(
            "The owner of the firm cannot be the party of a bill. " +
            "Enter money the owner puts in under Other income, and money the owner takes home under Expenses."
        )
    }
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
 * Fix #37: Validate all semantic constraints together.
 * Called before save to ensure transaction integrity.
 */
def validateAllSemanticConstraints() {
    validateCashOnlyConstraints()
    validatePartyTypeConstraints()
    validateLineItemsXorProductFields()
}

/**
 * Enforce: Either lineItems are populated OR old product fields, never both.
 * Prevents ambiguous invoices with multiple sources of truth.
 */
def validateLineItemsXorProductFields() {
    boolean hasLineItems = this.lineItems?.size() > 0
    boolean hasProductFields = this.product != null || (this.quantity ?: 0.0G) > 0.0G

    if (hasLineItems && hasProductFields) {
        throw new IllegalStateException(
            "Invoice cannot have both lineItems and product fields. " +
            "Use lineItems for multi-line invoices, or product+quantity+rate for single-line. " +
            "Transaction ID: ${this.id}"
        )
    }
}

// ===== PAYMENT HISTORY ENCAPSULATION (Hide Demeter chains) =====

List<PaymentHistory> getAdvancePayments() {
    this.paymentHistory?.findAll { it.paymentMode == PaymentMode.ADVANCE } ?: []
}

void clearAdvancePayments() {
    this.paymentHistory?.removeIf { it.paymentMode == PaymentMode.ADVANCE }
}

BigDecimal getInitialPaymentAmount() {
    def initialPayments = this.paymentHistory?.findAll { it.paymentMode != PaymentMode.ADVANCE &&
                                                           it.remarks?.contains("Initial") } ?: []
    initialPayments.sum { it.amount } ?: 0.0
}

Account getInitialPaymentAccount() {
    def initialPayments = this.paymentHistory?.findAll { it.paymentMode != PaymentMode.ADVANCE &&
                                                           it.remarks?.contains("Initial") } ?: []
    initialPayments.size() > 0 ? initialPayments[0].account : null
}

/** Is this a B2B transaction? (Party is GST-registered.) */
@Transient
boolean isB2B() {
    return party?.isRegistered() ?: false
}

/** Is this e-Way Bill eligible? (>= 50k and inter-state). Requires firmStateCode passed at rendering time. */
@Transient
boolean isEWayBillEligible(String firmStateCode, String buyerStateCode) {
    if (!firmStateCode?.trim() || !buyerStateCode?.trim()) return false
    return (amount ?: 0.0G) >= 50000.0G && firmStateCode != buyerStateCode
}

/** Can a regular tax invoice be viewed for this transaction?
 * Rules: SALE transactions only, and:
 *   - B2C: Always allowed (for billing purposes)
 *   - B2B: Not allowed (requires e-Invoice system)
 */
@Transient
boolean isRegularInvoiceViewable() {
    return type == TransactionType.SALE && !isB2B()
}

}