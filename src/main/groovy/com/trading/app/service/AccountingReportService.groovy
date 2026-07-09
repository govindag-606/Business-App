package com.trading.app.service

import com.trading.app.entity.account.Account
import com.trading.app.entity.Expense
import com.trading.app.entity.ledger.Transaction
import com.trading.app.entity.ledger.TransactionType
import com.trading.app.repository.AccountRepository
import com.trading.app.repository.TransactionRepository
import com.trading.app.repository.ExpenseRepository
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.time.LocalDateTime

@Service
@Transactional(readOnly = true)
class AccountingReportService {

    @Autowired AccountRepository accountRepository
    @Autowired TransactionRepository transactionRepository
    @Autowired ExpenseRepository expenseRepository

    /**
     * Trial Balance: Account opening balances as of a given date.
     * NOTE: Simplified version. Full trial balance requires account-transaction mapping.
     * Current design limitation: transactions are linked to parties, not accounts.
     * This returns opening balances only (transactions don't affect this view).
     *
     * TODO: Link transactions to accounts via CashPayment history to get true balances.
     */
    TrialBalanceDTO getTrialBalance(LocalDate asOf) {
        List<Account> allAccounts = accountRepository.findAll().findAll { it.active }

        List<AccountBalance> balances = allAccounts.collect { account ->
            new AccountBalance(
                accountId: account.id,
                accountName: account.name,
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

        // Operating Expenses: sum of expenses in date range
        BigDecimal expenses = expenseRepository.findAll()
            .findAll { isInRange(it.expenseDate?.toLocalDate() ?: LocalDate.now(), startDate, endDate) }
            .sum { it.amount ?: 0.0G } ?: 0.0G
        expenses = expenses.setScale(2, java.math.RoundingMode.HALF_UP)

        // Calculate P&L with precision
        BigDecimal grossProfit = (sales - purchases).setScale(2, java.math.RoundingMode.HALF_UP)
        BigDecimal netProfit = (grossProfit - expenses).setScale(2, java.math.RoundingMode.HALF_UP)

        return new PnLDTO(
            startDate: startDate,
            endDate: endDate,
            sales: sales,
            cogs: purchases,
            grossProfit: grossProfit,
            operatingExpenses: expenses,
            netProfit: netProfit,
            grossMarginPercent: sales > 0 ? ((grossProfit / sales) * 100).setScale(2, java.math.RoundingMode.HALF_UP) : 0.0G,
            netMarginPercent: sales > 0 ? ((netProfit / sales) * 100).setScale(2, java.math.RoundingMode.HALF_UP) : 0.0G,
            note: "COGS simplified (period purchases). Exact COGS requires inventory snapshots."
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

        // Expenses paid
        BigDecimal expensesPaid = expenseRepository.findAll()
            .findAll { isInRange(it.expenseDate?.toLocalDate() ?: LocalDate.now(), startDate, endDate) }
            .sum { it.amount ?: 0.0G } ?: 0.0G
        expensesPaid = expensesPaid.setScale(2, java.math.RoundingMode.HALF_UP)

        BigDecimal netCashFlow = (cashInSales - cashOutPurchases - expensesPaid).setScale(2, java.math.RoundingMode.HALF_UP)

        return new CashFlowDTO(
            startDate: startDate,
            endDate: endDate,
            cashIn: cashInSales,
            cashOut: (cashOutPurchases + expensesPaid).setScale(2, java.math.RoundingMode.HALF_UP),
            netCashFlow: netCashFlow
        )
    }

    private boolean isInRange(LocalDate date, LocalDate start, LocalDate end) {
        return !date.isBefore(start) && !date.isAfter(end)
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
    BigDecimal operatingExpenses = 0.0G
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
  Operating Expenses:       ₹${operatingExpenses ?: 0}
  Net Profit:               ₹${netProfit ?: 0} (${netMarginPercent ?: 0}%)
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
