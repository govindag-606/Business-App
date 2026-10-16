package com.trading.app.service
import groovy.transform.PackageScope
import com.trading.app.exception.InvalidTransactionException

import com.trading.app.exception.ValidationException
import com.trading.app.entity.Expense
import com.trading.app.repository.ExpenseRepository
import com.trading.app.util.InputValidator
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate

@Service
@Transactional
class ExpenseService {

    @PackageScope final ExpenseRepository expenseRepository
    @PackageScope final InputValidator inputValidator
    @PackageScope final FinancialYearService financialYearService

    ExpenseService(ExpenseRepository expenseRepository, InputValidator inputValidator, FinancialYearService financialYearService) {
        this.expenseRepository = expenseRepository
        this.inputValidator = inputValidator
        this.financialYearService = financialYearService
    }

    Expense createExpense(Expense expense) {
        if (expense.account == null)
            throw new ValidationException("Expense account is required — balances cannot reconcile without it.")
        if (expense.account.type == com.trading.app.entity.account.AccountType.LIABILITY)
            throw new ValidationException(
                "Expenses cannot be booked against a LIABILITY account ('${expense.account.accountHolderName}'). " +
                "Repay loans via 'Transfer between my accounts' instead.")
        inputValidator.validateDescription(expense.description, "Description")

        // Auto-calculate financial year based on expense date
        if (!expense.financialYear) {
            expense.financialYear = financialYearService.calculateFinancialYear(expense.expenseDate)
        }

        // Prevent creating expenses in closed financial years (same as transactions)
        List<String> closedYears = financialYearService.getClosedFinancialYears()
        if (closedYears.contains(expense.financialYear)) {
            throw new ValidationException(
                "Cannot create expense in closed financial year ${expense.financialYear}. " +
                "To record corrections, use adjustment entries."
            )
        }

        expenseRepository.save(expense)
    }

    void deleteExpense(Long id) {
        def expense = expenseRepository.findById(id)
            .orElseThrow { new InvalidTransactionException("Expense not found: $id") }
        if (expense.closedAt != null) {
            throw new ValidationException(
                "Cannot delete expense from closed financial year ${expense.financialYear}. " +
                "To record corrections, use adjustment entries."
            )
        }
        expenseRepository.delete(expense)
    }

    Expense getById(Long id) {
        expenseRepository.findById(id)
            .orElseThrow { new InvalidTransactionException("Expense not found: $id") }
    }

    List<Expense> getAllExpenses() {
        expenseRepository.findAllByOrderByExpenseDateDesc()
    }

    // Summary for a date range — used by reports and dashboard
    Map getSummary(LocalDate from, LocalDate to) {
        def expenses = expenseRepository.findByExpenseDateBetween(from, to)
        def byCategory = expenses.groupBy { it.category }
        def categorySums = byCategory.collectEntries { cat, list ->
            [(cat): list.sum { it.amount } ?: 0.0]
        }
        return [
            expenses  : expenses,
            total     : expenses.sum { it.amount } ?: 0.0,
            byCategory: categorySums
        ]
    }
}
