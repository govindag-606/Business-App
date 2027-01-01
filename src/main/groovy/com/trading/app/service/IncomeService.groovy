package com.trading.app.service

import com.trading.app.entity.Income
import com.trading.app.entity.IncomeCategory
import com.trading.app.entity.account.Account
import com.trading.app.entity.ledger.VoucherType
import com.trading.app.exception.InvalidTransactionException
import com.trading.app.exception.ValidationException
import com.trading.app.repository.AccountRepository
import com.trading.app.repository.IncomeRepository
import com.trading.app.util.InputValidator
import groovy.transform.PackageScope
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate

/**
 * Secondary income — mirrors ExpenseService shape. Enforces FY stamping and the same
 * closed-FY guards (so bank-interest or owner-capital entries can't appear inside a
 * closed year by accident).
 */
@Service
@Transactional
class IncomeService {

    private static final Logger log = LoggerFactory.getLogger(IncomeService.class)

    // IncomeCategory → seeded chart-of-accounts name.
    // OWNER_CAPITAL is Equity, not Income — fresh capital increases ownership, not profit.
    // See accounting-refactor.md Section 2.
    private static final Map<IncomeCategory, String> CATEGORY_TO_LEDGER_NAME = [
        (IncomeCategory.OWNER_CAPITAL) : "Capital A/c",
        (IncomeCategory.BANK_INTEREST) : "Interest Income",
        (IncomeCategory.REFUND)        : "Other Income",
        (IncomeCategory.ASSET_SALE)    : "Other Income",
        (IncomeCategory.MISC)          : "Other Income"
    ]

    @PackageScope final IncomeRepository incomeRepository
    @PackageScope final InputValidator inputValidator
    @PackageScope final FinancialYearService financialYearService
    @PackageScope final JournalService journalService
    @PackageScope final AccountRepository accountRepository

    IncomeService(IncomeRepository incomeRepository, InputValidator inputValidator,
                  FinancialYearService financialYearService,
                  JournalService journalService, AccountRepository accountRepository) {
        this.incomeRepository = incomeRepository
        this.inputValidator = inputValidator
        this.financialYearService = financialYearService
        this.journalService = journalService
        this.accountRepository = accountRepository
    }

    Income createIncome(Income income) {
        AccountService.requireMoneyAccount(income.account, "Income")
        inputValidator.validateAmount(income.amount)
        inputValidator.validateDescription(income.description, "Description")

        if (!income.financialYear) {
            income.financialYear = financialYearService.calculateFinancialYear(income.incomeDate)
        }

        List<String> closedYears = financialYearService.getClosedFinancialYears()
        if (closedYears.contains(income.financialYear)) {
            throw new ValidationException(
                "Cannot record income in closed financial year ${income.financialYear}. " +
                "To record corrections, use adjustment entries."
            )
        }

        def saved = incomeRepository.save(income)
        postJournalForIncome(saved)
        return saved
    }

    // Phase 1b dual-write: mirror the Income as a balanced JournalEntry.
    //
    //   OWNER_CAPITAL → Dr <bank-or-cash> / Cr Capital A/c (EQUITY)
    //   Other         → Dr <bank-or-cash> / Cr <income ledger>
    //
    // Silent-skip + log on failure — Phase 1b must not break the save path.
    private void postJournalForIncome(Income income, LocalDate date = income.incomeDate) {
        String ledgerName = CATEGORY_TO_LEDGER_NAME[income.category]
        if (ledgerName == null) {
            throw new ValidationException("Unmapped income category: ${income.category}")
        }
        Account sourceLedger = accountRepository.findFirstByIsSystemTrueAndAccountHolderName(ledgerName)
        if (sourceLedger == null) {
            throw new ValidationException(
                "Chart account '${ledgerName}' not seeded. Restart app to run ChartOfAccountsSeeder."
            )
        }
        def lines = [
            journalService.debit (income.account, income.amount),
            journalService.credit(sourceLedger,  income.amount)
        ]
        journalService.post(
            VoucherType.RECEIPT,
            date,
            narration(income),
            lines,
            null,
            "income:${income.id}" as String,
            financialYearService.calculateFinancialYear(date)
        )
    }

    private static String narration(Income income) { income.description ?: income.category.name() }

    /**
     * NEW-K (owner-approved 2026-12-30): edit an open income row in place; its journal is
     * reversed today and a fresh entry is re-posted with the same sourceRef "income:<id>".
     */
    @Transactional
    Income updateIncome(Long id, Income updates) {
        def existing = incomeRepository.findById(id)
            .orElseThrow { new InvalidTransactionException("Income not found: ${id}") }
        if (existing.closedAt != null) {
            throw new ValidationException(
                "Cannot edit income from closed financial year ${existing.financialYear}."
            )
        }
        AccountService.requireMoneyAccount(updates.account, "Income")
        inputValidator.validateAmount(updates.amount)
        inputValidator.validateDescription(updates.description, "Description")

        boolean moneyChanged = existing.amount.compareTo(updates.amount) != 0 ||
            existing.category != updates.category || existing.account?.id != updates.account.id
        LocalDate movedTo = existing.incomeDate != updates.incomeDate ? updates.incomeDate : null

        existing.incomeDate       = updates.incomeDate
        existing.amount           = updates.amount
        existing.category         = updates.category
        existing.description      = updates.description
        existing.receivedFrom     = updates.receivedFrom
        existing.referenceNumber  = updates.referenceNumber
        existing.remarks          = updates.remarks
        existing.account          = updates.account
        existing.financialYear    = financialYearService.calculateFinancialYear(existing.incomeDate)
        if (financialYearService.getClosedFinancialYears().contains(existing.financialYear)) {
            throw new ValidationException(
                "Cannot move income to closed financial year ${existing.financialYear}."
            )
        }
        def saved = incomeRepository.save(existing)
        journalService.correct("income:${id}" as String, narration(saved), moneyChanged, movedTo) { LocalDate on -> postJournalForIncome(saved, on) }
        return saved
    }

    void deleteIncome(Long id) {
        def income = incomeRepository.findById(id)
            .orElseThrow { new InvalidTransactionException("Income not found: $id") }
        if (income.closedAt != null) {
            throw new ValidationException(
                "Cannot delete income from closed financial year ${income.financialYear}. " +
                "To record corrections, use adjustment entries."
            )
        }
        LocalDate today = LocalDate.now()
        journalService.reverseBySourceRef("income:${id}" as String, today, financialYearService.calculateFinancialYear(today))
        incomeRepository.delete(income)
    }

    Income getById(Long id) {
        incomeRepository.findById(id)
            .orElseThrow { new InvalidTransactionException("Income not found: $id") }
    }

    List<Income> getAllIncome() {
        incomeRepository.findAllByOrderByIncomeDateDesc()
    }

    Map getSummary(LocalDate from, LocalDate to) {
        def entries = incomeRepository.findByIncomeDateBetween(from, to)
        def byCategory = entries.groupBy { it.category }
        def categorySums = byCategory.collectEntries { cat, list ->
            [(cat): list.sum { it.amount } ?: 0.0]
        }
        return [
            entries   : entries,
            total     : entries.sum { it.amount } ?: 0.0,
            byCategory: categorySums
        ]
    }
}
