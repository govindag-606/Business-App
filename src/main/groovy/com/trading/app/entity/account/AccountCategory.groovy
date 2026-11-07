package com.trading.app.entity.account

/**
 * The five standard account categories of double-entry bookkeeping.
 *
 * Determines sign on the Balance Sheet / P&L and which Dr/Cr increases the account:
 *   ASSET      — Dr increases, Cr decreases. Balance Sheet left side.
 *   LIABILITY  — Cr increases, Dr decreases. Balance Sheet right side.
 *   EQUITY     — Cr increases, Dr decreases. Balance Sheet right side.
 *   INCOME     — Cr increases.               P&L credit side.
 *   EXPENSE    — Dr increases.               P&L debit side.
 *
 * The existing Account.type (CASH / BANK / LIABILITY) stays as a granular sub-type
 * for backward compat. `category` is the standard-accounting classification layered
 * on top so JournalLines post to the right side of the Balance Sheet / P&L.
 */
enum AccountCategory {
    ASSET,
    LIABILITY,
    EQUITY,
    INCOME,
    EXPENSE
}
