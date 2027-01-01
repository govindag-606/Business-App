package com.trading.app.util

import com.trading.app.entity.account.Account
import com.trading.app.entity.account.AccountCategory
import com.trading.app.entity.account.AccountType

/**
 * The one place that says where a ledger account belongs, in two vocabularies:
 *   tallyName / head — Tally's predefined group and the balance-sheet head above it (accountant view, CSV exports)
 *   plainName        — what a shop owner would call it (default screens)
 * Declaration order is the order in which groups are printed.
 */
enum LedgerGroup {
    CAPITAL          ('Capital Account',          'Capital Account',     'Your own money in the business'),
    LOANS            ('Loans (Liability)',        'Loans (Liability)',   'Loans to repay'),
    DUTIES_AND_TAXES ('Duties & Taxes',           'Current Liabilities', 'GST to pay (collected less paid)'),
    SUNDRY_CREDITORS ('Sundry Creditors',         'Current Liabilities', 'You have to pay suppliers'),
    CUSTOMER_ADVANCES('Advance from Customers',   'Current Liabilities', 'Advance taken from customers'),
    OTHER_LIABILITIES('Current Liabilities',      'Current Liabilities', 'Other amounts to pay'),

    FIXED_ASSETS     ('Fixed Assets',             'Fixed Assets',        'Machines, vehicles and equipment'),
    STOCK            ('Stock-in-Hand',            'Current Assets',      'Stock of goods'),
    SUNDRY_DEBTORS   ('Sundry Debtors',           'Current Assets',      'Customers have to pay you'),
    CASH             ('Cash-in-Hand',             'Current Assets',      'Cash'),
    BANK             ('Bank Accounts',            'Current Assets',      'Money in bank'),
    SUPPLIER_ADVANCES('Loans & Advances (Asset)', 'Current Assets',      'Advance given to suppliers'),
    GST_CREDIT       ('Duties & Taxes',           'Current Assets',      'GST credit left (paid less collected)'),
    OTHER_ASSETS     ('Current Assets',           'Current Assets',      'Other things you own'),

    SALES            ('Sales Accounts',           'Sales Accounts',      'Sales'),
    PURCHASES        ('Purchase Accounts',        'Purchase Accounts',   'Cost of goods sold'),
    COST_OF_SALES    ('Direct Expenses',          'Direct Expenses',     'Cost of goods sold'),
    INDIRECT_INCOME  ('Indirect Incomes',         'Indirect Incomes',    'Other income'),
    INDIRECT_EXPENSE ('Indirect Expenses',        'Indirect Expenses',   'Running expenses')

    final String tallyName
    final String head
    final String plainName

    LedgerGroup(String tallyName, String head, String plainName) {
        this.tallyName = tallyName
        this.head = head
        this.plainName = plainName
    }

    // Seeded chart accounts (ChartOfAccountsSeeder) that their category alone cannot place.
    private static final Map<String, LedgerGroup> BY_SYSTEM_NAME = [
        'Debtors (Receivables)': SUNDRY_DEBTORS,
        'Inventory'            : STOCK,
        'Fixed Assets'         : FIXED_ASSETS,
        'GST Input'            : DUTIES_AND_TAXES,      // both GST ledgers together, as in Tally; GST_CREDIT: see getBalanceSheet
        'Supplier Advances'    : SUPPLIER_ADVANCES,
        'Creditors (Payables)' : SUNDRY_CREDITORS,
        'Customer Advances'    : CUSTOMER_ADVANCES,
        'GST Output'           : DUTIES_AND_TAXES,
        'Sales'                : SALES,
        'Purchases'            : PURCHASES,
        'Cost of Goods Sold'   : COST_OF_SALES
    ].asImmutable()

    private static final Map<AccountCategory, LedgerGroup> BY_CATEGORY = [
        (AccountCategory.ASSET)    : OTHER_ASSETS,
        (AccountCategory.LIABILITY): OTHER_LIABILITIES,
        (AccountCategory.EQUITY)   : CAPITAL,
        (AccountCategory.INCOME)   : INDIRECT_INCOME,
        (AccountCategory.EXPENSE)  : INDIRECT_EXPENSE
    ].asImmutable()

    static LedgerGroup of(Account account) {
        switch (account.type) {
            case AccountType.CASH:      return CASH
            case AccountType.BANK:      return BANK
            case AccountType.LIABILITY: return LOANS
        }
        if (account.partyId != null) {
            return account.category == AccountCategory.LIABILITY ? SUNDRY_CREDITORS : SUNDRY_DEBTORS
        }
        LedgerGroup named = account.isSystem ? BY_SYSTEM_NAME[account.accountHolderName] : null
        return named ?: BY_CATEGORY[account.category]
    }

    /** Same, but a party is a debtor or a creditor by the side its balance (debit positive) is on. */
    static LedgerGroup of(Account account, BigDecimal signedBalance) {
        LedgerGroup group = of(account)
        if (!(group in [SUNDRY_DEBTORS, SUNDRY_CREDITORS]) || signedBalance.signum() == 0) return group
        return signedBalance.signum() > 0 ? SUNDRY_DEBTORS : SUNDRY_CREDITORS
    }
}
