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
    TransactionType type
    TransactionCategory transactionCategory
    BigDecimal paidAmount
    BigDecimal dueAmount
    String invoiceNumber
    String vehicleNumber
    String shippingAddress
    String dispatchFrom
    String remarks
    String notes
    Date notesUpdatedAt
    Date dateCreated
    Date lastUpdated
    Integer paymentCount
    List<PaymentHistoryDTO> paymentHistory = []
    BigDecimal firmAnnualTurnover = 0.0G  // From FirmSettings for e-Invoice eligibility check

    TransactionDTO(Transaction txn, Integer paymentCount = 0, BigDecimal firmAnnualTurnover = 0.0G) {
        this.id = txn.id
        this.partyId = txn.party?.id
        this.partyName = txn.party?.name
        this.partyIsRegistered = txn.party?.isRegistered() ?: false
        this.productId = txn.product?.id
        this.productName = txn.product?.name
        this.productUnit = txn.product?.unit
        this.transactionDate = txn.transactionDate
        this.quantity = txn.quantity
        this.rate = txn.rate
        this.discountAmount = txn.discountAmount ?: 0.0G
        this.amount = txn.amount
        this.type = txn.type
        this.transactionCategory = txn.transactionCategory
        this.paidAmount = txn.paidAmount
        this.dueAmount = txn.dueAmount
        this.invoiceNumber = txn.invoiceNumber
        this.vehicleNumber = txn.vehicleNumber
        this.shippingAddress = txn.shippingAddress
        this.dispatchFrom = txn.dispatchFrom
        this.remarks = txn.remarks
        this.notes = txn.notes
        this.notesUpdatedAt = txn.notesUpdatedAt
        this.dateCreated = txn.dateCreated
        this.lastUpdated = txn.lastUpdated
        this.paymentCount = paymentCount
        this.paymentHistory = (txn.paymentHistory ?: []).collect { new PaymentHistoryDTO(it) }
        this.firmAnnualTurnover = firmAnnualTurnover
    }

    boolean isB2B() {
        return partyIsRegistered
    }

    boolean isEWayBillEligible(String firmStateCode, String buyerStateCode) {
        if (!firmStateCode?.trim() || !buyerStateCode?.trim()) return false
        return (amount ?: 0.0G) >= 50000.0G && firmStateCode != buyerStateCode
    }

    boolean isRegularInvoiceViewable() {
        if (type != TransactionType.SALE) return false
        if (!isB2B()) return true  // B2C always allowed
        return (firmAnnualTurnover ?: 0.0G) <= 50000000.0G  // B2B only if firm < ₹5cr
    }
}
