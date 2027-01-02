package com.trading.app.dto

import com.trading.app.entity.ledger.Transaction
import com.trading.app.entity.ledger.TransactionType
import com.trading.app.entity.ledger.TransactionCategory
import java.io.Serializable
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * Data Transfer Object for Transaction.
 * Includes only essential fields; prevents lazy-load of paymentHistory collection.
 */
class TransactionDTO implements Serializable {
    Long id
    Long partyId
    String partyName
    Boolean partyIsRegistered = false
    Long productId
    String productName
    String productUnit
    LocalDateTime transactionDate
    BigDecimal quantity
    BigDecimal rate
    BigDecimal discountAmount
    BigDecimal amount
    BigDecimal gstAmount       // single-line GST included in amount (Transaction.applyProductGst)
    BigDecimal roundOff        // paise added or taken off a sale, included in amount; empty on bills from before V12
    boolean cancelled          // keeps its number, counts for nothing
    TransactionType type
    TransactionCategory transactionCategory
    BigDecimal paidAmount
    BigDecimal dueAmount
    String invoiceNumber
    String billNumber          // what every page and the print show, see Transaction.getBillNumber
    String vehicleNumber
    String shippingAddress
    String dispatchFrom
    String remarks
    String notes
    String paymentTerms
    LocalDate dueDate
    String ewayBillNumber
    Date notesUpdatedAt
    Date dateCreated
    Date lastUpdated
    Integer paymentCount
    String financialYear
    Long fySequence
    List<PaymentHistoryDTO> paymentHistory = []

    /** True when this row, or another row of the same bill, has a PRIMARY_BILL document — View Invoice will serve that PDF. */
    boolean hasPrimaryBill = false

    TransactionDTO(Transaction txn, Integer paymentCount = 0) {
        this.id = txn.id
        this.partyId = txn.party?.id
        // For walk-in transactions the backing party is the firm's internal "Walk-in Customer";
        // the actual customer name typed by the user lives on txn.customerName. Prefer that.
        this.partyName = txn.customerName ?: txn.party?.name
        this.partyIsRegistered = txn.party?.isRegistered() ?: false
        this.productId = txn.product?.id
        this.productName = txn.product?.name
        this.productUnit = txn.product?.unit
        this.transactionDate = txn.transactionDate
        this.quantity = txn.quantity
        this.rate = txn.rate
        this.discountAmount = txn.discountAmount ?: 0.0G
        this.amount = txn.amount
        this.gstAmount = txn.gstAmount ?: 0.0G
        this.roundOff = txn.roundOff
        this.cancelled = txn.cancelledAt != null
        this.type = txn.type
        this.transactionCategory = txn.transactionCategory
        this.paidAmount = txn.paidAmount
        this.dueAmount = txn.dueAmount
        this.invoiceNumber = txn.invoiceNumber
        this.billNumber = txn.billNumber
        this.vehicleNumber = txn.vehicleNumber
        this.shippingAddress = txn.shippingAddress
        this.dispatchFrom = txn.dispatchFrom
        this.remarks = txn.remarks
        this.notes = txn.notes
        this.paymentTerms = txn.paymentTerms
        this.dueDate = txn.dueDate
        this.ewayBillNumber = txn.ewayBillNumber
        this.notesUpdatedAt = txn.notesUpdatedAt
        this.dateCreated = txn.dateCreated
        this.lastUpdated = txn.lastUpdated
        this.paymentCount = paymentCount
        this.financialYear = txn.financialYear
        this.fySequence = txn.fySequence
        this.paymentHistory = (txn.paymentHistory ?: []).collect { new PaymentHistoryDTO(it) }
    }

    boolean isB2B() {
        return partyIsRegistered
    }

    boolean isEWayBillEligible(String firmStateCode, String buyerStateCode) {
        if (!firmStateCode?.trim() || !buyerStateCode?.trim()) return false
        return (amount ?: 0.0G) >= 50000.0G && firmStateCode != buyerStateCode
    }

    boolean isRegularInvoiceViewable() {
        return type == TransactionType.SALE && !isB2B()
    }

    /** Show the "View Invoice" button if either an uploaded bill exists OR we can render one. */
    boolean isInvoiceViewable() {
        return hasPrimaryBill || isRegularInvoiceViewable()
    }
}
