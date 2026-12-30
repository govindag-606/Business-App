package com.trading.app.dto

import com.trading.app.entity.ReconciliationStatus
import com.trading.app.entity.ledger.CashPayment
import com.trading.app.entity.ledger.PaymentType
import com.trading.app.entity.ledger.PaymentMode
import java.io.Serializable
import java.time.LocalDate

/**
 * Data Transfer Object for CashPayment.
 * Excludes lazy-loaded Party and Account relationships.
 */
class CashPaymentDTO implements Serializable {
    Long id
    Long partyId
    String partyName
    LocalDate paymentDate
    BigDecimal amount
    String description
    PaymentMode paymentMode
    PaymentType type
    String referenceNumber
    String remarks
    Long accountId
    String accountName
    ReconciliationStatus reconciliationStatus
    Date dateCreated
    Date lastUpdated

    CashPaymentDTO(CashPayment payment) {
        this.id = payment.id
        this.partyId = payment.party?.id
        this.partyName = payment.party?.name
        this.paymentDate = payment.paymentDate
        this.amount = payment.amount
        this.description = payment.description
        this.paymentMode = payment.paymentMode
        this.type = payment.type
        this.referenceNumber = payment.referenceNumber
        this.remarks = payment.remarks
        this.accountId = payment.account?.id
        this.accountName = payment.account?.accountHolderName
        this.reconciliationStatus = payment.reconciliationStatus
        this.dateCreated = payment.dateCreated
        this.lastUpdated = payment.lastUpdated
    }
}
