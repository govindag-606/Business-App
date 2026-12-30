package com.trading.app.service

import com.trading.app.entity.account.Account
import com.trading.app.entity.account.AccountType
import com.trading.app.entity.ExpenseCategory
import com.trading.app.entity.IncomeCategory
import com.trading.app.entity.ledger.Transaction
import com.trading.app.entity.ledger.TransactionType
import com.trading.app.entity.party.PartyType
import com.trading.app.repository.AccountRepository
import com.trading.app.repository.ExpenseRepository
import com.trading.app.repository.IncomeRepository
import com.trading.app.repository.InventoryRepository
import com.trading.app.repository.PartyRepository
import com.trading.app.repository.TransactionRepository
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

import java.math.RoundingMode
import java.time.LocalDate

/**
 * DEPRECATED — use {@link LedgerReportService} instead.
 *
 * This service was the legacy entity-based report engine: it computed balances by
 * walking source rows (CashPayment, PaymentHistory, Expense, Income, Transaction,
 * Party.currentBalance, Account.openingBalance) and derived equity as A − L. It is
 * kept during the migration window so (a) the Reports page can show both views for
 * cross-validation and (b) existing tests don't need rewriting at once.
 *
 * All new readers should route through LedgerReportService, which sources from
 * journal_line and reflects every double-entry posting correctly, including
 * Customer/Supplier Advances, Opening Balance Equity, inventory asset postings,
 * and asset disposal gains/losses.
 *
 * Retirement checklist (next PR):
 *   • Remove AccountingReportService.getBalanceSheet/getProfitAndLoss/getCashFlow/getTrialBalance usages from ReportController.
 *   • Remove duplicate HTML blocks from reports.html.
 *   • Decide whether to keep Account.openingBalance as a convenience field or delete it (ledger now carries it).
 *   • Delete this class, its DTOs, and backfill the test fixtures to not depend on them.
 */
@Deprecated
@Service
@Transactional(readOnly = true)
class AccountingReportService {

    @Autowired AccountRepository accountRepository
    @Autowired TransactionRepository transactionRepository
    @Autowired ExpenseRepository expenseRepository
    @Autowired IncomeRepository incomeRepository
    @Autowired InventoryRepository inventoryRepository
    @Autowired PartyRepository partyRepository
    @Autowired AccountService accountService
    @Autowired AssetService assetService

    /**
     * Trial Balance: Account opening balances as of a given date.
     * NOTE: Simplified version. Full trial balance requires account-transaction mapping.
     * Current design limitation: transactions are linked to parties, not accounts.
     * This returns opening balances only (transactions don't affect this view).
     *
     * TODO: Link transactions to accounts via CashPayment history to get true balances.
     */
    TrialBalanceDTO getTrialBalance(LocalDate asOf) {
        // Include inactive accounts too: a deactivated account with historical activity still belongs on TB (see NEW-E).
        List<Account> allAccounts = accountRepository.findAll()

        List<AccountBalance> balances = allAccounts.collect { account ->
            new AccountBalance(
                accountId: account.id,
                accountName: account.accountHolderName,
                accountType: account.type,
                debit: account.openingBalance ?: 0.0G,  // Starting balance
                credit: 0.0G,  // No credit tracking without account-transaction link
                balance: account.openingBalance ?: 0.0G
            )
        }

        BigDecimal totalDebit = balances.sum { it.debit ?: 0.0G }

        return new TrialBalanceDTO(
            asOfDate: asOf,
            accounts: balances,
            totalDebit: totalDebit,
            totalCredit: 0.0G,
            isBalanced: true,
            note: "Simplified Trial Balance (opening balances only). Full version requires account-transaction mapping."
        )
    }

    /**
     * Profit & Loss Statement for a date range.
     * Returns: Sales - COGS - Expenses = Net Profit
     *
     * NOTE: SIMPLIFIED COGS calculation.
     * True COGS = Opening Inventory + Purchases - Closing Inventory
     * Current: Using Period Purchase Amount as proxy for COGS
     * This works for trading businesses with low inventory variance.
     *
     * TODO: Calculate closing inventory from Inventory table for precise COGS.
     */
    PnLDTO getProfitAndLoss(LocalDate startDate, LocalDate endDate) {
        // Load all transactions once (not per-type)
        List<Transaction> txnsInRange = transactionRepository.findAll()
            .findAll { isInRange(it.transactionDate.toLocalDate(), startDate, endDate) }

        // Sales: sum of all SALE transaction amounts
        BigDecimal sales = txnsInRange
            .findAll { it.type == TransactionType.SALE }
            .sum { it.amount ?: 0.0G } ?: 0.0G
        sales = sales.setScale(2, java.math.RoundingMode.HALF_UP)

        // COGS (simplified): sum of PURCHASE amounts
        BigDecimal purchases = txnsInRange
            .findAll { it.type == TransactionType.PURCHASE }
            .sum { it.amount ?: 0.0G } ?: 0.0G
        purchases = purchases.setScale(2, java.math.RoundingMode.HALF_UP)

        // Operating Expenses: in-range + exclude OWNER_DRAWING (personal, not business expense)
        BigDecimal expenses = expenseRepository.findAll()
            .findAll { isInRange(it.expenseDate ?: LocalDate.now(), startDate, endDate) }
            .findAll { it.category != ExpenseCategory.OWNER_DRAWING }
            .sum { it.amount ?: 0.0G } ?: 0.0G
        expenses = expenses.setScale(2, java.math.RoundingMode.HALF_UP)

        // Other Income: in-range + exclude OWNER_CAPITAL (equity injection, not business income)
        BigDecimal otherIncome = incomeRepository.findAll()
            .findAll { isInRange(it.incomeDate ?: LocalDate.now(), startDate, endDate) }
            .findAll { it.category != IncomeCategory.OWNER_CAPITAL }
            .sum { it.amount ?: 0.0G } ?: 0.0G
        otherIncome = otherIncome.setScale(2, java.math.RoundingMode.HALF_UP)

        // Calculate P&L with precision
        BigDecimal grossProfit = (sales - purchases).setScale(2, java.math.RoundingMode.HALF_UP)
        BigDecimal netProfit = (grossProfit + otherIncome - expenses).setScale(2, java.math.RoundingMode.HALF_UP)

        return new PnLDTO(
            startDate: startDate,
            endDate: endDate,
            sales: sales,
            cogs: purchases,
            grossProfit: grossProfit,
            otherIncome: otherIncome,
            operatingExpenses: expenses,
            netProfit: netProfit,
            grossMarginPercent: sales > 0 ? ((grossProfit / sales) * 100).setScale(2, java.math.RoundingMode.HALF_UP) : 0.0G,
            netMarginPercent: sales > 0 ? ((netProfit / sales) * 100).setScale(2, java.math.RoundingMode.HALF_UP) : 0.0G,
            note: "Owner drawings excluded from expenses; owner capital excluded from income. COGS simplified (period purchases)."
        )
    }

    /**
     * Cash Flow Statement: incoming vs outgoing cash.
     * Incoming: sales paid + advances received
     * Outgoing: purchases paid + expenses paid + advances given
     */
    CashFlowDTO getCashFlow(LocalDate startDate, LocalDate endDate) {
        List<Transaction> txnsInRange = transactionRepository.findAll()
            .findAll { isInRange(it.transactionDate.toLocalDate(), startDate, endDate) }

        // Cash IN: payments received on sales
        BigDecimal cashInSales = txnsInRange
            .findAll { it.type == TransactionType.SALE }
            .sum { it.paidAmount ?: 0.0G } ?: 0.0G
        cashInSales = cashInSales.setScale(2, java.math.RoundingMode.HALF_UP)

        // Cash OUT: payments made on purchases
        BigDecimal cashOutPurchases = txnsInRange
            .findAll { it.type == TransactionType.PURCHASE }
            .sum { it.paidAmount ?: 0.0G } ?: 0.0G
        cashOutPurchases = cashOutPurchases.setScale(2, java.math.RoundingMode.HALF_UP)

        // Cash IN: all income (bank interest, owner capital, refunds, asset sale) — real inflows
        BigDecimal incomeReceived = incomeRepository.findAll()
            .findAll { isInRange(it.incomeDate ?: LocalDate.now(), startDate, endDate) }
            .sum { it.amount ?: 0.0G } ?: 0.0G
        incomeReceived = incomeReceived.setScale(2, java.math.RoundingMode.HALF_UP)

        // Cash OUT: all expenses incl. OWNER_DRAWING — drawings are real cash leaving the business
        BigDecimal expensesPaid = expenseRepository.findAll()
            .findAll { isInRange(it.expenseDate ?: LocalDate.now(), startDate, endDate) }
            .sum { it.amount ?: 0.0G } ?: 0.0G
        expensesPaid = expensesPaid.setScale(2, java.math.RoundingMode.HALF_UP)

        BigDecimal totalIn = (cashInSales + incomeReceived).setScale(2, java.math.RoundingMode.HALF_UP)
        BigDecimal totalOut = (cashOutPurchases + expensesPaid).setScale(2, java.math.RoundingMode.HALF_UP)
        BigDecimal netCashFlow = (totalIn - totalOut).setScale(2, java.math.RoundingMode.HALF_UP)

        return new CashFlowDTO(
            startDate: startDate,
            endDate: endDate,
            cashIn: totalIn,
            cashOut: totalOut,
            netCashFlow: netCashFlow
        )
    }

    private boolean isInRange(LocalDate date, LocalDate start, LocalDate end) {
        return !date.isBefore(start) && !date.isAfter(end)
    }

    /**
     * Balance Sheet (as of a date). Derived from existing source rows — no stored equity.
     *
     *   ASSETS      = Σ(CASH + BANK account balances)
     *                 + inventory @ avg cost
     *                 + Σ(party net receivables)        [parties where currentBalance > 0 excluding proprietor]
     *                 + Σ(fixed asset book value today) [if AssetService available]
     *
     *   LIABILITIES = Σ(LIABILITY account balances = amount still owed)
     *                 + Σ(party net payables)           [parties where currentBalance < 0 excluding proprietor]
     *                 + Σ(customer advances received)   [we owe them goods/refund]
     *                 − Σ(advances given to suppliers)  [they owe us goods — net off the payables side]
     *
     *   EQUITY (owner's share) = ASSETS − LIABILITIES    [derived; no stored row]
     *
     * `asOf` is kept but only used for Asset depreciation — all balances are "live now"
     * because the ledger carries no time-slicing beyond FY lock. Document this clearly.
     */
    BalanceSheetDTO getBalanceSheet(LocalDate asOf) {
        if (asOf == null) asOf = LocalDate.now()

        def allAccounts = accountRepository.findAll()  // keep inactive with history — see NEW-E
        BigDecimal cashAndBank = allAccounts
            .findAll { it.type == AccountType.CASH || it.type == AccountType.BANK }
            .sum { accountService.computeBalance(it) } ?: 0.0G
        BigDecimal loansPayable = allAccounts
            .findAll { it.type == AccountType.LIABILITY }
            .sum { accountService.computeBalance(it) } ?: 0.0G

        BigDecimal inventoryValue = inventoryRepository.findAll()
            .sum { (it.quantity ?: 0.0G) * (it.averagePrice ?: 0.0G) } ?: 0.0G

        def parties = partyRepository.findAll().findAll { it.type != PartyType.PROPRIETOR }
        BigDecimal partyReceivables = parties.findAll { (it.currentBalance ?: 0.0G) > 0 }.sum { it.currentBalance } ?: 0.0G
        BigDecimal partyPayables = parties.findAll { (it.currentBalance ?: 0.0G) < 0 }.sum { -it.currentBalance } ?: 0.0G
        BigDecimal advancesFromCustomers = parties.sum { it.advanceReceived ?: 0.0G } ?: 0.0G
        BigDecimal advancesToSuppliers   = parties.sum { it.advanceGiven ?: 0.0G } ?: 0.0G

        BigDecimal fixedAssets = assetService.totalBookValue(asOf)

        BigDecimal totalAssets = (cashAndBank + inventoryValue + partyReceivables + advancesToSuppliers + fixedAssets)
            .setScale(2, RoundingMode.HALF_UP)
        BigDecimal totalLiabilities = (loansPayable + partyPayables + advancesFromCustomers)
            .setScale(2, RoundingMode.HALF_UP)
        BigDecimal equity = (totalAssets - totalLiabilities).setScale(2, RoundingMode.HALF_UP)

        return new BalanceSheetDTO(
            asOf: asOf,
            cashAndBank: cashAndBank.setScale(2, RoundingMode.HALF_UP),
            inventoryValue: inventoryValue.setScale(2, RoundingMode.HALF_UP),
            partyReceivables: partyReceivables.setScale(2, RoundingMode.HALF_UP),
            advancesToSuppliers: advancesToSuppliers.setScale(2, RoundingMode.HALF_UP),
            fixedAssets: fixedAssets.setScale(2, RoundingMode.HALF_UP),
            totalAssets: totalAssets,
            loansPayable: loansPayable.setScale(2, RoundingMode.HALF_UP),
            partyPayables: partyPayables.setScale(2, RoundingMode.HALF_UP),
            advancesFromCustomers: advancesFromCustomers.setScale(2, RoundingMode.HALF_UP),
            totalLiabilities: totalLiabilities,
            ownersEquity: equity,
            note: "Balances are 'live now'. 'As of' only affects fixed-asset depreciation. Owner's equity is derived (A − L); not a cash claim."
        )
    }
}

// ===== DTOs =====

class TrialBalanceDTO {
    LocalDate asOfDate
    List<AccountBalance> accounts
    BigDecimal totalDebit
    BigDecimal totalCredit
    boolean isBalanced
    String note  // Limitations or caveats

    @Override
    String toString() {
        "Trial Balance as of $asOfDate: Debits=$totalDebit, Credits=$totalCredit, Balanced=$isBalanced"
    }
}

class AccountBalance {
    Long accountId
    String accountName
    Object accountType  // AccountType enum
    BigDecimal debit
    BigDecimal credit
    BigDecimal balance
}

class PnLDTO {
    LocalDate startDate
    LocalDate endDate
    BigDecimal sales = 0.0G
    BigDecimal cogs = 0.0G  // Cost of Goods Sold (simplified: period purchases)
    BigDecimal grossProfit = 0.0G
    BigDecimal otherIncome = 0.0G       // bank interest, commission, etc. — excludes owner capital
    BigDecimal operatingExpenses = 0.0G  // excludes owner drawings
    BigDecimal netProfit = 0.0G
    BigDecimal grossMarginPercent = 0.0G
    BigDecimal netMarginPercent = 0.0G
    String note  // Limitations or caveats

    @Override
    String toString() {
        """
Profit & Loss Statement: ${startDate ?: 'N/A'} to ${endDate ?: 'N/A'}
  Sales:                    ₹${sales ?: 0}
  COGS:                     ₹${cogs ?: 0}
  Gross Profit:             ₹${grossProfit ?: 0} (${grossMarginPercent ?: 0}%)
  Other Income:             ₹${otherIncome ?: 0}
  Operating Expenses:       ₹${operatingExpenses ?: 0}
  Net Profit:               ₹${netProfit ?: 0} (${netMarginPercent ?: 0}%)
  Note: $note
        """.stripIndent()
    }
}

class BalanceSheetDTO {
    LocalDate asOf

    // Assets
    BigDecimal cashAndBank = 0.0G
    BigDecimal inventoryValue = 0.0G
    BigDecimal partyReceivables = 0.0G
    BigDecimal advancesToSuppliers = 0.0G
    BigDecimal fixedAssets = 0.0G
    BigDecimal totalAssets = 0.0G

    // Liabilities
    BigDecimal loansPayable = 0.0G
    BigDecimal partyPayables = 0.0G
    BigDecimal advancesFromCustomers = 0.0G
    BigDecimal totalLiabilities = 0.0G

    // Equity (derived)
    BigDecimal ownersEquity = 0.0G

    String note

    @Override
    String toString() {
        """
Balance Sheet as of ${asOf}:
  Cash + Bank:            ₹${cashAndBank}
  Inventory @ avg cost:   ₹${inventoryValue}
  Customers owe us:       ₹${partyReceivables}
  Advances to suppliers:  ₹${advancesToSuppliers}
  Fixed assets:           ₹${fixedAssets}
  TOTAL ASSETS            ₹${totalAssets}
  ---
  Loans payable:          ₹${loansPayable}
  We owe suppliers:       ₹${partyPayables}
  Customer advances:      ₹${advancesFromCustomers}
  TOTAL LIABILITIES       ₹${totalLiabilities}
  ---
  OWNER'S EQUITY (A − L): ₹${ownersEquity}
  Note: $note
        """.stripIndent()
    }
}

class CashFlowDTO {
    LocalDate startDate
    LocalDate endDate
    BigDecimal cashIn
    BigDecimal cashOut
    BigDecimal netCashFlow

    @Override
    String toString() {
        """
Cash Flow Statement: $startDate to $endDate
  Cash In:                  ₹$cashIn
  Cash Out:                 ₹$cashOut
  Net Cash Flow:            ₹$netCashFlow
        """.stripIndent()
    }
}
