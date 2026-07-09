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
     * Trial Balance: sum of debits and credits by account as of a given date.
     * Returns balance (debit - credit) for each account.
     */
    TrialBalanceDTO getTrialBalance(LocalDate asOf) {
        List<Account> allAccounts = accountRepository.findAll().findAll { it.active }

        List<AccountBalance> balances = allAccounts.collect { account ->
            // All transactions up to asOf date
            List<Transaction> txns = transactionRepository.findAll()
                .findAll { it.transactionDate.toLocalDate() <= asOf }

            // For bank accounts: deposits are debits (increase balance), withdrawals are credits (decrease)
            BigDecimal debit = account.openingBalance ?: 0.0G
            BigDecimal credit = 0.0G

            // Add SALE transaction amounts (increases account)
            txns.findAll { it.type == TransactionType.SALE }.each {
                debit = debit + (it.amount ?: 0.0G)
            }

            // Add PURCHASE transaction amounts (decreases account via payment)
            txns.findAll { it.type == TransactionType.PURCHASE }.each {
                credit = credit + (it.paidAmount ?: 0.0G)
            }

            new AccountBalance(
                accountId: account.id,
                accountName: account.name,
                accountType: account.type,
                debit: debit,
                credit: credit,
                balance: debit - credit
            )
        }

        BigDecimal totalDebit = balances.sum { it.debit ?: 0.0G }
        BigDecimal totalCredit = balances.sum { it.credit ?: 0.0G }

        return new TrialBalanceDTO(
            asOfDate: asOf,
            accounts: balances,
            totalDebit: totalDebit,
            totalCredit: totalCredit,
            isBalanced: (totalDebit - totalCredit).abs() < 0.01G  // Allow for rounding
        )
    }

    /**
     * Profit & Loss Statement for a date range.
     * Returns: Sales - COGS - Expenses = Net Profit
     */
    PnLDTO getProfitAndLoss(LocalDate startDate, LocalDate endDate) {
        // Sales: sum of all SALE transaction amounts
        BigDecimal sales = 0.0G
        transactionRepository.findAll()
            .findAll { it.type == TransactionType.SALE && isInRange(it.transactionDate.toLocalDate(), startDate, endDate) }
            .each { sales = sales + (it.amount ?: 0.0G) }

        // COGS: sum of all PURCHASE transaction amounts (cost of goods sold)
        BigDecimal purchases = 0.0G
        transactionRepository.findAll()
            .findAll { it.type == TransactionType.PURCHASE && isInRange(it.transactionDate.toLocalDate(), startDate, endDate) }
            .each { purchases = purchases + (it.amount ?: 0.0G) }

        // Operating Expenses: sum of all expenses
        BigDecimal expenses = 0.0G
        expenseRepository.findAll()
            .findAll { isInRange(it.expenseDate?.toLocalDate() ?: LocalDate.now(), startDate, endDate) }
            .each { expenses = expenses + (it.amount ?: 0.0G) }

        // Calculate P&L
        BigDecimal grossProfit = sales - purchases
        BigDecimal netProfit = grossProfit - expenses

        return new PnLDTO(
            startDate: startDate,
            endDate: endDate,
            sales: sales,
            cogs: purchases,
            grossProfit: grossProfit,
            operatingExpenses: expenses,
            netProfit: netProfit,
            grossMarginPercent: sales > 0 ? ((grossProfit / sales) * 100).setScale(2, java.math.RoundingMode.HALF_UP) : 0.0G,
            netMarginPercent: sales > 0 ? ((netProfit / sales) * 100).setScale(2, java.math.RoundingMode.HALF_UP) : 0.0G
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
        BigDecimal cashInSales = 0.0G
        txnsInRange.findAll { it.type == TransactionType.SALE }.each {
            cashInSales = cashInSales + (it.paidAmount ?: 0.0G)
        }

        // Cash OUT: payments made on purchases
        BigDecimal cashOutPurchases = 0.0G
        txnsInRange.findAll { it.type == TransactionType.PURCHASE }.each {
            cashOutPurchases = cashOutPurchases + (it.paidAmount ?: 0.0G)
        }

        // Expenses paid
        BigDecimal expensesPaid = 0.0G
        expenseRepository.findAll()
            .findAll { isInRange(it.expenseDate?.toLocalDate() ?: LocalDate.now(), startDate, endDate) }
            .each { expensesPaid = expensesPaid + (it.amount ?: 0.0G) }

        BigDecimal netCashFlow = cashInSales - cashOutPurchases - expensesPaid

        return new CashFlowDTO(
            startDate: startDate,
            endDate: endDate,
            cashIn: cashInSales,
            cashOut: cashOutPurchases + expensesPaid,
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
    BigDecimal cogs = 0.0G  // Cost of Goods Sold (purchases)
    BigDecimal grossProfit = 0.0G
    BigDecimal operatingExpenses = 0.0G
    BigDecimal netProfit = 0.0G
    BigDecimal grossMarginPercent = 0.0G
    BigDecimal netMarginPercent = 0.0G

    @Override
    String toString() {
        """
Profit & Loss Statement: ${startDate ?: 'N/A'} to ${endDate ?: 'N/A'}
  Sales:                    ₹${sales ?: 0}
  COGS:                     ₹${cogs ?: 0}
  Gross Profit:             ₹${grossProfit ?: 0} (${grossMarginPercent ?: 0}%)
  Operating Expenses:       ₹${operatingExpenses ?: 0}
  Net Profit:               ₹${netProfit ?: 0} (${netMarginPercent ?: 0}%)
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
