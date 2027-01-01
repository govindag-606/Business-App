package com.trading.app.entity.ledger

/**
 * The user-facing voucher types that produce a JournalEntry.
 * Hidden from the shopkeeper UI; surfaced in Accountant Tools / Day Book.
 *
 *   SALE      — "New Sale" form                → Dr Debtor / Cr Sales
 *   PURCHASE  — "New Purchase" form            → Dr Purchases / Cr Creditor
 *   RECEIPT   — "Money In" (party/interest/capital)   → Dr Bank-or-Cash / Cr source
 *   PAYMENT   — "Money Out" (party/expense/drawing)   → Dr target / Cr Bank-or-Cash
 *   CONTRA    — bank ↔ cash transfer                   → Dr to-account / Cr from-account
 *   CREDIT_NOTE / DEBIT_NOTE — goods back from a customer / to a supplier
 *   JOURNAL   — manual adjustment entry (accountant-only, Phase 3+)
 */
enum VoucherType {
    SALE,
    PURCHASE,
    RECEIPT,
    PAYMENT,
    CONTRA,
    JOURNAL,
    CREDIT_NOTE,
    DEBIT_NOTE
}
