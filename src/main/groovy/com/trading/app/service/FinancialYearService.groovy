package com.trading.app.service

import com.trading.app.entity.ledger.Transaction
import com.trading.app.entity.Expense
import com.trading.app.entity.account.Account
import com.trading.app.entity.User
import com.trading.app.entity.party.Party
import com.trading.app.repository.TransactionRepository
import com.trading.app.repository.ExpenseRepository
import com.trading.app.repository.FirmSettingsRepository
import com.trading.app.repository.UserRepository
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.cache.annotation.Cacheable
import org.springframework.cache.annotation.CacheEvict
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import com.trading.app.util.FinancialYears
import java.time.LocalDate
import java.time.YearMonth

@Service
@Transactional
class FinancialYearService {

    @Autowired TransactionRepository transactionRepository
    @Autowired ExpenseRepository expenseRepository
    @Autowired FirmSettingsRepository firmSettingsRepository
    @Autowired UserRepository userRepository
    @Autowired com.trading.app.repository.IncomeRepository incomeRepository
    @Autowired com.trading.app.repository.AccountRepository accountRepository
    @Autowired com.trading.app.repository.JournalEntryRepository journalEntryRepository
    @Autowired JournalService journalService
    @Autowired LedgerReportService ledgerReportService
    @Autowired org.springframework.cache.CacheManager cacheManager

    /**
     * Financial year label of a date: 1 April – 31 March (Indian income tax and GST), e.g. "2024-25".
     * @throws IllegalStateException if date is null
     */
    String calculateFinancialYear(LocalDate date) {
        if (date == null) {
            throw new IllegalStateException("Cannot calculate financial year: date is null")
        }
        return FinancialYears.labelOf(date)
    }

    /**
     * Close a financial year: mark all transactions and expenses in that FY as locked (atomic batch update).
     * Once closed, transactions cannot be edited; only adjustment entries (marked as corrections) are allowed.
     * REQUIRES: User must be account owner (admin). Cannot close future FYs.
     * @throws IllegalArgumentException if FY format invalid or FY is in future
     * @throws IllegalStateException if already closed
     */
    @Transactional
    void closeFinancialYear(String financialYear) {
        // Validate FY format (e.g., "2024-25")
        if (!financialYear.matches(/\d{4}-\d{2}/)) {
            throw new IllegalArgumentException("Invalid financial year format: $financialYear. Expected format: YYYY-YY")
        }
        int startYear = Integer.parseInt(financialYear.substring(0, 4))
        String expectedLabel = "${startYear}-${String.format('%02d', (startYear + 1) % 100)}"
        if (financialYear != expectedLabel) {
            throw new IllegalArgumentException("Invalid financial year: $financialYear. Did you mean $expectedLabel?")
        }

        // Parse FY to check it's not in future
        LocalDate today = LocalDate.now()
        LocalDate fyEndDate = fyEnd(financialYear)
        if (!today.isAfter(fyEndDate)) {
            throw new IllegalArgumentException("Cannot close financial year $financialYear before it ends on $fyEndDate. Current date: $today")
        }

        // Check if already closed (use cached list)
        List<String> closedYears = getClosedFinancialYears()
        if (closedYears.contains(financialYear)) {
            throw new IllegalStateException("Financial year $financialYear is already closed")
        }

        requireFirmOwner()

        // Drawings and opening balances are closed up to the year's end, so an older year closed later would count them twice.
        String older = financialYearStates().findAll { !it.value && it.key < financialYear }.keySet().min()
        if (older) throw new IllegalStateException("Close $older first: it is older and still open.")

        // Atomic batch update: close all transactions in FY (single UPDATE statement)
        int txnsClosed = transactionRepository.closeFinancialYear(financialYear)

        // Atomic batch update: close all expenses in FY (single UPDATE statement)
        int expensesClosed = expenseRepository.closeFinancialYear(financialYear)

        // Atomic batch update: close all income rows in FY (editing after close would silently alter the
        // historical P&L — IncomeService already respects closedAt, so this flips the switch).
        int incomesClosed = incomeRepository.closeFinancialYear(financialYear)

        // Phase 5: post closing journals that roll the P&L into Capital A/c and
        // close Drawings into Capital. After this, I/E accounts show zero balance for
        // the closed FY, equity accounts carry forward.
        postClosingJournals(financialYear, fyEndDate)
        journalEntryRepository.closeBetween(fyStart(financialYear), fyEndDate)
        if (!financialYearStates()[financialYear]) {
            throw new IllegalStateException("There is nothing to close in $financialYear: nothing is recorded in that year.")
        }
        evictClosedYearsAfterCommit()
    }

    // Clear the closed-years cache only once the close is committed: evicting earlier (or via
    // clearClosedYearsCache(), whose @CacheEvict is skipped on a call from inside this bean) lets a
    // concurrent read re-cache the pre-close list, and writes into the closed year would pass.
    private void evictClosedYearsAfterCommit() {
        Closure evict = { cacheManager.getCache("closedFinancialYears")?.clear() }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                void afterCommit() { evict() }
            })
        } else {
            evict()
        }
    }

    // Phase 5 — year-end close journals.
    //
    // After I/E are frozen, post two closing entries:
    //   1. Transfer net profit (Income − Expense) to Capital A/c:
    //        Dr Income accounts (each balance)      ─┐
    //                                                ├─ Dr sum = net income
    //        Cr Expense accounts (each balance)     ─┘
    //        Cr Capital A/c (net profit, if positive) / Dr if net loss
    //   2. Close Drawings into Capital:
    //        Dr Capital A/c
    //        Cr Drawings A/c
    //
    // Idempotent via sourceRef "fyClose:${fy}" and "fyDrawings:${fy}".
    private void postClosingJournals(String financialYear, LocalDate fyEndDate) {
        def pnl = ledgerReportService.getProfitAndLoss(fyStart(financialYear), fyEndDate)
        def capital  = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("Capital A/c")
        def drawings = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("Drawings A/c")
        if (capital == null || drawings == null) {
            throw new IllegalStateException(
                "Cannot close FY ${financialYear}: chart of accounts missing Capital A/c / Drawings A/c. " +
                "Seed the chart of accounts and retry."
            )
        }

        // 1. Close I/E into the proprietor's Capital A/c (Indian proprietorship practice;
        //    Retained Earnings is a company concept)
        def closingLines = []
        // A head can stand on its other side: round-off in our favour, or last year's expense lowered this year.
        Closure close = { Account account, BigDecimal credit ->
            closingLines << (credit.signum() > 0 ? journalService.credit(account, credit) : journalService.debit(account, credit.abs()))
        }
        pnl.income  .each { close(it.account, it.balance.negate()) }
        pnl.expenses.each { close(it.account, it.balance) }
        BigDecimal netProfit = pnl.netProfit as BigDecimal
        if (netProfit.signum() > 0) {
            closingLines << journalService.credit(capital, netProfit)
        } else if (netProfit.signum() < 0) {
            closingLines << journalService.debit(capital, netProfit.abs())
        }
        if (closingLines.size() >= 2) {
            journalService.post(
                com.trading.app.entity.ledger.VoucherType.JOURNAL,
                fyEndDate,
                "FY ${financialYear} closing: P&L → Capital A/c",
                closingLines, null, "fyClose:${financialYear}" as String, financialYear
            )
        }

        // 2. Close Drawings into Capital (if drawings non-zero)
        // accountBalance is credit-positive for equity; money taken out sits on the debit side.
        BigDecimal drawingsBalance = ledgerReportService.accountBalance(
            drawings, LocalDate.of(1900,1,1), fyEndDate).negate()
        if (drawingsBalance.signum() > 0) {
            journalService.post(
                com.trading.app.entity.ledger.VoucherType.JOURNAL,
                fyEndDate,
                "FY ${financialYear} closing: Drawings → Capital",
                [ journalService.debit (capital,  drawingsBalance),
                  journalService.credit(drawings, drawingsBalance) ],
                null, "fyDrawings:${financialYear}" as String, financialYear
            )
        }

        // 3. NEW-H (owner-approved 2026-12-30): close Opening Balance Equity → Capital A/c
        // so the balance sheet reads one clean capital number instead of two parallel equity rows.
        // Idempotent via sourceRef; a FY that is reopened and re-closed will not double-post.
        def openingEquity = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("Opening Balance Equity")
        if (openingEquity != null) {
            BigDecimal openingBalance = ledgerReportService.accountBalance(
                openingEquity, LocalDate.of(1900,1,1), fyEndDate)
            if (openingBalance.signum() != 0) {
                // Opening Balance Equity is natural-credit (equity). A positive balance means we owe
                // ourselves money (seed capital): debit it to zero, credit Capital A/c. Negative flips.
                def lines = openingBalance.signum() > 0
                    ? [ journalService.debit (openingEquity, openingBalance),
                        journalService.credit(capital,       openingBalance) ]
                    : [ journalService.credit(openingEquity, openingBalance.abs()),
                        journalService.debit (capital,       openingBalance.abs()) ]
                journalService.post(
                    com.trading.app.entity.ledger.VoucherType.JOURNAL,
                    fyEndDate,
                    "FY ${financialYear} closing: Opening Balance Equity → Capital",
                    lines, null, "fyOpeningEquity:${financialYear}" as String, financialYear
                )
            }
        }
    }

    private static LocalDate fyEnd(String fy) {
        return FinancialYears.endOf(fy)
    }

    private static LocalDate fyStart(String fy) {
        return FinancialYears.startOf(fy)
    }

    /**
     * List all closed financial years (sorted newest first).
     * Cached to avoid repeated full-table scans. Invalidated when FY is closed.
     */
    // Keyed per firm: without a key every tenant shared one cached list, so one firm's closed
    // years blocked (or failed to block) entries in another firm's books.
    @Cacheable(value = "closedFinancialYears",
               key = "T(java.util.Objects).toString(T(com.trading.app.security.TenantContext).getUserId())")
    List<String> getClosedFinancialYears() {
        return financialYearStates().findAll { it.value }.keySet().sort().reverse()
    }

    /**
     * May nothing dated in this year be added, changed or removed? True for a closed year and for every year before it:
     * an entry there would change the opening figures of a year that was already handed in. Labels sort by year.
     * Same cache as the list above, so the same eviction clears it.
     */
    @Cacheable(value = "closedFinancialYears",
               key = "'locked:' + T(java.util.Objects).toString(T(com.trading.app.security.TenantContext).getUserId()) + ':' + #financialYear")
    boolean isClosed(String financialYear) {
        String last = getClosedFinancialYears().max()
        return financialYear != null && last != null && financialYear <= last
    }

    /** Financial years that have data, have fully ended and are not closed yet — oldest first. */
    @Transactional(readOnly = true)
    List<String> getClosableFinancialYears() {
        LocalDate today = LocalDate.now()
        return financialYearStates().findAll { !it.value && today.isAfter(fyEnd(it.key)) }.keySet().sort()
    }

    /** financialYear → true if any transaction, expense, income or voucher of that year is closed, or a later year is. */
    private Map<String, Boolean> financialYearStates() {
        Map<String, Boolean> closedByYear = [:]
        Closure add = { String fy, Object closed -> closedByYear[fy] = (closedByYear[fy] ?: false) || (closed as Boolean) }
        [transactionRepository, expenseRepository, incomeRepository].each { repo ->
            repo.findFinancialYearClosedFlags().each { Object[] row -> add(row[0] as String, row[1]) }
        }
        journalEntryRepository.findMonthClosedFlags().each { Object[] row ->
            add(FinancialYears.labelOf(LocalDate.of(row[0] as int, row[1] as int, 1)), row[2])
        }
        String last = closedByYear.findAll { it.value }.keySet().max()
        return closedByYear.collectEntries { fy, closed -> [fy, closed || (last != null && fy < last)] }
    }

    @CacheEvict(value = "closedFinancialYears", allEntries = true)
    void clearClosedYearsCache() {
        // Cache invalidation on FY close
    }

    /**
     * Only FIRM users may close their own financial year. ADMIN and anonymous callers are rejected.
     * Multi-tenant isolation already restricts the FY data; this guard restricts the operation itself.
     */
    private void requireFirmOwner() {
        def auth = SecurityContextHolder.getContext().getAuthentication()
        if (auth == null || !auth.isAuthenticated() || auth.name == null) {
            throw new AccessDeniedException("Authentication required to close a financial year")
        }
        User user = userRepository.findByUsername(auth.name).orElse(null)
        // Only a FIRM_ADMIN of the firm can close the FY; editors and viewers cannot.
        if (user == null ||
            user.role != com.trading.app.security.Roles.FIRM_ADMIN ||
            user.firmId == null) {
            throw new AccessDeniedException("Only a firm admin can close the financial year")
        }
    }

    /**
     * Check if a transaction is editable (not locked by FY closing).
     */
    boolean isEditable(Transaction transaction) {
        return transaction.closedAt == null
    }

    /**
     * Check if an expense is editable (not locked by FY closing).
     */
    boolean isEditable(Expense expense) {
        return expense.closedAt == null
    }

    /**
     * Get summary of a closed financial year: total sales, purchases, expenses, profit.
     */
    ClosedYearSummaryDTO getClosedYearSummary(String financialYear) {
        BigDecimal totalSales = transactionRepository.findAll()
            .findAll { it.financialYear == financialYear && it.type.name() == 'SALE' }
            .sum { it.amount ?: 0.0G } ?: 0.0G

        BigDecimal totalPurchases = transactionRepository.findAll()
            .findAll { it.financialYear == financialYear && it.type.name() == 'PURCHASE' }
            .sum { it.amount ?: 0.0G } ?: 0.0G

        BigDecimal totalExpenses = expenseRepository.findAll()
            .findAll { it.financialYear == financialYear }
            .findAll { it.category != com.trading.app.entity.ExpenseCategory.OWNER_DRAWING }
            .sum { it.amount ?: 0.0G } ?: 0.0G

        BigDecimal totalOtherIncome = incomeRepository.findAll()
            .findAll { it.financialYear == financialYear }
            .findAll { it.category != com.trading.app.entity.IncomeCategory.OWNER_CAPITAL }
            .sum { it.amount ?: 0.0G } ?: 0.0G

        BigDecimal grossProfit = totalSales - totalPurchases
        BigDecimal netProfit = grossProfit + totalOtherIncome - totalExpenses

        return new ClosedYearSummaryDTO(
            financialYear: financialYear,
            totalSales: totalSales,
            totalPurchases: totalPurchases,
            totalOtherIncome: totalOtherIncome,
            totalExpenses: totalExpenses,
            grossProfit: grossProfit,
            netProfit: netProfit,
            closedAt: new Date()
        )
    }
}

class ClosedYearSummaryDTO {
    String financialYear
    BigDecimal totalSales
    BigDecimal totalPurchases
    BigDecimal totalOtherIncome = 0.0G
    BigDecimal totalExpenses
    BigDecimal grossProfit
    BigDecimal netProfit
    Date closedAt

    @Override
    String toString() {
        """
Financial Year $financialYear (Closed)
  Total Sales:       ₹$totalSales
  Total Purchases:   ₹$totalPurchases
  Gross Profit:      ₹$grossProfit
  Other Income:      ₹$totalOtherIncome
  Total Expenses:    ₹$totalExpenses
  Net Profit:        ₹$netProfit
  Closed At:         $closedAt
        """.stripIndent()
    }
}
