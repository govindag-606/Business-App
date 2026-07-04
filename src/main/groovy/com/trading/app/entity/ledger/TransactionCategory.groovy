package com.trading.app.entity.ledger

enum TransactionCategory {
    STOCK("Stock Transaction", "Purchase/sale with inventory movement"),
    CASH_ONLY("Cash Only", "Advance or payment without inventory movement")

    String label
    String description

    TransactionCategory(String label, String description) {
        this.label = label
        this.description = description
    }
}
