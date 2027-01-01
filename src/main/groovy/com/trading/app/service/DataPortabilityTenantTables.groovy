package com.trading.app.service

/**
 * NEW7 (owner-approved 2026-12-30): tenant-table metadata extracted from
 * DataPortabilityService. Shape stays constant across export/import; keeping
 * the list, the source-ref table mapping and the remap helper in one place
 * makes "adding a new tenant table" a single-file change.
 */
class DataPortabilityTenantTables {

    static final List<Map<String, Object>> TENANT_TABLES = [
        [name: 'PARTY',                       fks: [:]],
        [name: 'PRODUCT',                     fks: [:]],
        [name: 'ACCOUNT',                     fks: [:], softFks: ['PARTY_ID': 'PARTY', 'PARENT_ACCOUNT_ID': 'ACCOUNT']],
        [name: 'FIRM_SETTINGS',               fks: [:], softFks: ['DEFAULT_BANK_ACCOUNT_ID': 'ACCOUNT']],
        [name: 'SAVED_ADDRESS',               fks: [:], optional: true],
        [name: 'INVOICE_COUNTER',             fks: [:], optional: true],
        [name: 'ASSET',                       fks: [:], optional: true],
        [name: 'ACCOUNT_TRANSFER',            fks: ['FROM_ACCOUNT_ID': 'ACCOUNT', 'TO_ACCOUNT_ID': 'ACCOUNT'], optional: true],
        [name: 'INCOME',                      fks: ['ACCOUNT_ID': 'ACCOUNT'], optional: true],
        [name: 'INVENTORY',                   fks: ['PRODUCT_ID': 'PRODUCT']],
        [name: 'TRANSACTION',                 fks: ['PARTY_ID': 'PARTY', 'PRODUCT_ID': 'PRODUCT']],
        [name: 'INVOICE_LINE_ITEM',           fks: ['TRANSACTION_ID': 'TRANSACTION', 'PRODUCT_ID': 'PRODUCT'], optional: true],
        [name: 'CASH_PAYMENT',                fks: ['PARTY_ID': 'PARTY', 'ACCOUNT_ID': 'ACCOUNT']],
        [name: 'PAYMENT_HISTORY',             fks: ['TRANSACTION_ID': 'TRANSACTION', 'ACCOUNT_ID': 'ACCOUNT']],
        [name: 'EXPENSE',                     fks: ['ACCOUNT_ID': 'ACCOUNT']],
        [name: 'TRANSACTION_RECONCILIATION',  fks: ['TRANSACTION_ID': 'TRANSACTION', 'MATCHED_PAYMENT_ID': 'PAYMENT_HISTORY']],
        [name: 'CREDIT_DEBIT_NOTE',           fks: ['PARTY_ID': 'PARTY'], softFks: ['ORIGINAL_TRANSACTION_ID': 'TRANSACTION'], optional: true],
        [name: 'DOCUMENT',                    fks: ['PARTY_ID': 'PARTY', 'TRANSACTION_ID': 'TRANSACTION']],
        [name: 'JOURNAL_ENTRY',               fks: [:], optional: true],
        [name: 'JOURNAL_LINE',                fks: ['JOURNAL_ENTRY_ID': 'JOURNAL_ENTRY', 'ACCOUNT_ID': 'ACCOUNT'], optional: true],
        // Access-control rows (added 2026-12-31). APP_USER sub-user rows are handled
        // separately in DataPortabilityService (they have no FIRM_ID column); these two
        // tables are keyed on FIRM_ID and their FKs → APP_USER are remapped via
        // remap['APP_USER'] which is populated before the loop runs.
        [name: 'USER_CAPABILITY',             fks: ['USER_ID': 'APP_USER'], optional: true],
        [name: 'PERMISSION_AUDIT',            fks: ['TARGET_USER_ID': 'APP_USER', 'CHANGED_BY_USER_ID': 'APP_USER'], optional: true]
    ]

    /** JOURNAL_ENTRY.SOURCE_REF is "<kind>:<id>[:suffix]"; which table each kind's id belongs to. */
    static final Map<String, String> SOURCE_REF_TABLES = [
        accountOpening: 'ACCOUNT', loanRepay: 'ACCOUNT', loanReceive: 'ACCOUNT', accountTransfer: 'ACCOUNT_TRANSFER',
        transaction: 'TRANSACTION', advance: 'TRANSACTION', cogs: 'TRANSACTION', inventoryIn: 'TRANSACTION',
        asset: 'ASSET', assetDep: 'ASSET', assetDispose: 'ASSET', cashPayment: 'CASH_PAYMENT',
        expense: 'EXPENSE', income: 'INCOME', payment: 'PAYMENT_HISTORY', openingStock: 'PRODUCT',
        note: 'CREDIT_DEBIT_NOTE', stockReturn: 'CREDIT_DEBIT_NOTE', advanceNet: 'PARTY'
    ]

    static List<String> tenantTablesChildrenFirst() {
        TENANT_TABLES.reverse().collect { it.name as String }
    }

    static String remapSourceRef(String ref, Map<String, Map<Long, Long>> remap) {
        List<String> parts = ref.split(':', 3) as List
        // "reverse:entry:<id>" marks a voucher as already reversed; the old id would point at some other voucher.
        // A reversal is always written after the voucher it reverses, so that one is imported already.
        if (parts.size() == 3 && parts[0] == 'reverse' && parts[1] == 'entry' && parts[2].isLong()) {
            Long entryId = remap['JOURNAL_ENTRY']?.get(parts[2] as Long)
            return entryId == null ? ref : "reverse:entry:${entryId}"
        }
        String table = SOURCE_REF_TABLES[parts[0]]
        if (table == null || parts.size() < 2 || !parts[1].isLong()) return ref
        Long newId = remap[table]?.get(parts[1] as Long)
        if (newId == null) return ref
        parts[1] = newId.toString()
        return parts.join(':')
    }
}
