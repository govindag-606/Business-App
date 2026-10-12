package com.trading.app.entity

/**
 * Role of a document attached to a transaction.
 * PRIMARY_BILL — the actual invoice/bill PDF; max one per transaction; served by View Invoice.
 * SUPPORTING  — anything else (transport LR, e-way bill, delivery note, cert, etc.); 0..N per txn.
 */
enum DocumentKind {
    PRIMARY_BILL,
    SUPPORTING
}
