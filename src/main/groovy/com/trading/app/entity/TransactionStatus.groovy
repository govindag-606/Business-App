package com.trading.app.entity

enum TransactionStatus {
    ACTIVE("Active", "Transaction is current and active"),
    REVERSED("Reversed", "Transaction has been reversed"),
    CANCELLED("Cancelled", "Transaction has been cancelled")

    String label
    String description

    TransactionStatus(String label, String description) {
        this.label = label
        this.description = description
    }
}
