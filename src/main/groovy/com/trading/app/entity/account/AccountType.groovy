package com.trading.app.entity.account

/**
 * User-facing sub-type for Cash / Bank / Loan accounts.
 *
 * NULL on Account means "this is a chart-of-accounts row" (Sales, Rent, Capital,
 * Debtors control, etc.) — classified by `category` alone and excluded from
 * cash/bank/payment dropdowns by `getAssetAccounts()`.
 *
 *   CASH      — cash on hand (category = ASSET)
 *   BANK      — bank account (category = ASSET)
 *   LIABILITY — loan payable, hand loan, proprietor loan.
 *               openingBalance = amount owed at start. computeBalance returns
 *               "amount still owed" by flipping transfer signs.
 *   LEDGER    — DEPRECATED. Legacy value for chart-of-accounts rows; new rows use NULL.
 *               StartupSeed migrates any surviving 'LEDGER' type to NULL on boot.
 */
enum AccountType {
    CASH,
    BANK,
    LIABILITY,

    @Deprecated
    LEDGER
}
