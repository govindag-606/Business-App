package com.trading.app.entity

/**
 * Categories for "secondary" income — anything that lands in a cash/bank account
 * but isn't a sale to a party. Owner capital injections, bank interest, refunds
 * from non-party sources, sale of fixed assets, etc.
 */
enum IncomeCategory {
    OWNER_CAPITAL,
    BANK_INTEREST,
    REFUND,
    ASSET_SALE,
    MISC
}
