package com.trading.app.entity.ledger

enum TransactionStatus {
    ACTIVE("Active", "Transaction is current and active")

    String label
    String description

    TransactionStatus(String label, String description) {
        this.label = label
        this.description = description
    }
}
