package com.trading.app.entity.ledger

enum NoteType {
    CREDIT,   // issued against a SALE: we owe the buyer
    DEBIT     // issued against a PURCHASE: supplier owes us
}
