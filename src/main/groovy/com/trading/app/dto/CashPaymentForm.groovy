package com.trading.app.dto

class CashPaymentForm {
    Long partyId
    String type
    BigDecimal amount
    String paymentDate
    String description
    String referenceNumber
    String remarks
    Long accountId
    String paymentMode
}
