package com.trading.app.entity

enum PaymentMode {
    CASH,
    CHEQUE,
    ONLINE,
    BANK_TRANSFER,
    OPENING,    // For opening balance CashPayment
    ADVANCE     // For advance payments in PaymentHistory
}
