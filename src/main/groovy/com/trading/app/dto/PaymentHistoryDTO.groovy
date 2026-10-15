package com.trading.app.dto

import com.trading.app.entity.ledger.PaymentHistory
import com.trading.app.entity.ledger.PaymentMode
import java.io.Serializable
import java.time.LocalDate

/**
 * Data Transfer Object for PaymentHistory.
 * Excludes lazy-loaded Transaction and Account relationships.
 */
class PaymentHistoryDTO implements Serializable {
    Long id
    Long transactionId
    BigDecimal amount
    LocalDate paymentDate
    PaymentMode paymentMode
    String referenceNumber
    String remarks
    Long accountId
    String accountName
    Date dateCreated
    Date lastUpdated

    PaymentHistoryDTO(PaymentHistory payment) {
        this.id = payment.id
        this.transactionId = payment.transaction?.id
        this.amount = payment.amount
        this.paymentDate = payment.paymentDate
        this.paymentMode = payment.paymentMode
        this.referenceNumber = payment.referenceNumber
        this.remarks = payment.remarks
        this.accountId = payment.account?.id
        this.accountName = payment.account?.accountHolderName
        this.dateCreated = payment.dateCreated
        this.lastUpdated = payment.lastUpdated
    }
}
