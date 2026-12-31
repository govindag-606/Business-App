package com.trading.app.service
import groovy.transform.PackageScope
import com.trading.app.exception.InvalidTransactionException

import com.trading.app.exception.ValidationException
import com.trading.app.entity.Expense
import com.trading.app.entity.ExpenseCategory
import com.trading.app.entity.account.Account
import com.trading.app.entity.ledger.VoucherType
import com.trading.app.repository.AccountRepository
import com.trading.app.repository.ExpenseRepository
import com.trading.app.util.InputValidator
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate

@Service
@Transactional
class ExpenseService {

    private static final Logger log = LoggerFactory.getLogger(ExpenseService.class)

    // ExpenseCategory → seeded chart-of-accounts name.
    // OWNER_DRAWING is intentionally Equity, not Expense — it reduces capital, not profit.
    // See accounting-refactor.md Section 2 (Equity bucket).
    private static final Map<ExpenseCategory, String> CATEGORY_TO_LEDGER_NAME = [
        (ExpenseCategory.TRANSPORT)     : "Transport",
        (ExpenseCategory.RENT)          : "Rent",
        (ExpenseCategory.SALARY)        : "Salary",
        (ExpenseCategory.MISC)          : "Misc Expenses",
        (ExpenseCategory.OWNER_DRAWING) : "Drawings A/c"
    ]

    @PackageScope final ExpenseRepository expenseRepository
    @PackageScope final InputValidator inputValidator
    @PackageScope final FinancialYearService financialYearService
    @PackageScope final JournalService journalService
    @PackageScope final AccountRepository accountRepository

    ExpenseService(ExpenseRepository expenseRepository, InputValidator inputValidator,
                   FinancialYearService financialYearService,
                   JournalService journalService, AccountRepository accountRepository) {
        this.expenseRepository = expenseRepository
        this.inputValidator = inputValidator
        this.financialYearService = financialYearService
        this.journalService = journalService
        this.accountRepository = accountRepository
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

        def saved = expenseRepository.save(expense)
        postJournalForExpense(saved)
        return saved
    }

    // Phase 1b dual-write: mirror the Expense as a balanced JournalEntry.
    //
    //   OWNER_DRAWING → Dr Drawings A/c (EQUITY) / Cr <bank-or-cash>
    //   Other         → Dr <expense ledger>      / Cr <bank-or-cash>
    //
    // Silent-skip + log on failure — Phase 1b must not break the save path.
    private void postJournalForExpense(Expense expense) {
        String ledgerName = CATEGORY_TO_LEDGER_NAME[expense.category]
        if (ledgerName == null) {
            throw new ValidationException("Unmapped expense category: ${expense.category}")
        }
        Account targetLedger = accountRepository.findFirstByIsSystemTrueAndAccountHolderName(ledgerName)
        if (targetLedger == null) {
            throw new ValidationException(
                "Chart account '${ledgerName}' not seeded. Restart app to run ChartOfAccountsSeeder."
            )
        }
        def lines = [
            journalService.debit (targetLedger,  expense.amount),
            journalService.credit(expense.account, expense.amount)
        ]
        journalService.post(
            VoucherType.PAYMENT,
            expense.expenseDate,
            expense.description ?: "${expense.category.name()}",
            lines,
            null,
            "expense:${expense.id}" as String,
            expense.financialYear
        )
    }

    /**
     * NEW-K (owner-approved 2026-12-30): edit an open expense in place. The source row
     * keeps its id; its journal is reversed (today-dated) and a fresh journal is re-posted
     * with the same sourceRef "expense:<id>", so the audit trail shows old → reversal → new.
     */
    @Transactional
    Expense updateExpense(Long id, Expense updates) {
        def existing = expenseRepository.findById(id)
            .orElseThrow { new InvalidTransactionException("Expense not found: ${id}") }
        if (existing.closedAt != null) {
            throw new ValidationException(
                "Cannot edit expense from closed financial year ${existing.financialYear}."
            )
        }
        if (updates.account == null)
            throw new ValidationException("Expense account is required.")
        inputValidator.validateDescription(updates.description, "Description")

        LocalDate today = LocalDate.now()
        journalService.reverseBySourceRef("expense:${id}" as String, today, financialYearService.calculateFinancialYear(today))

        existing.expenseDate      = updates.expenseDate
        existing.amount           = updates.amount
        existing.category         = updates.category
        existing.description      = updates.description
        existing.paidTo           = updates.paidTo
        existing.referenceNumber  = updates.referenceNumber
        existing.remarks          = updates.remarks
        existing.account          = updates.account
        existing.financialYear    = financialYearService.calculateFinancialYear(existing.expenseDate)
        if (financialYearService.getClosedFinancialYears().contains(existing.financialYear)) {
            throw new ValidationException(
                "Cannot move expense to closed financial year ${existing.financialYear}."
            )
        }
        def saved = expenseRepository.save(existing)
        postJournalForExpense(saved)
        return saved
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
        LocalDate today = LocalDate.now()
        journalService.reverseBySourceRef("expense:${id}" as String, today, financialYearService.calculateFinancialYear(today))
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
