package com.trading.app.service

import com.trading.app.entity.ledger.Transaction
import com.trading.app.entity.Expense
import com.trading.app.entity.FirmSettings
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
import java.time.LocalDate
import java.time.YearMonth

@Service
@Transactional
class FinancialYearService {

    @Autowired TransactionRepository transactionRepository
    @Autowired ExpenseRepository expenseRepository
    @Autowired FirmSettingsRepository firmSettingsRepository
    @Autowired FirmSettingsService firmSettingsService
    @Autowired UserRepository userRepository
    @Autowired com.trading.app.repository.IncomeRepository incomeRepository
    @Autowired com.trading.app.repository.AccountRepository accountRepository
    @Autowired JournalService journalService
    @Autowired LedgerReportService ledgerReportService
    @Autowired org.springframework.cache.CacheManager cacheManager

    /**
     * Calculate financial year (FY) from a given date.
     * FY = FirmSettings.financialYearStart month/day to next year's same month/day - 1.
     * Example: FY start = 1 April → "2024-25" for dates 1 Apr 2024 - 31 Mar 2025.
     * @throws IllegalStateException if FirmSettings not found, date is null, or FY start not configured
     */
    String calculateFinancialYear(LocalDate date) {
        if (date == null) {
            throw new IllegalStateException("Cannot calculate financial year: date is null")
        }

        FirmSettings firm = firmSettingsService.getSettings()
        if (firm == null) {
            throw new IllegalStateException("Cannot calculate financial year: FirmSettings not configured. Please set up firm settings first.")
        }

        LocalDate fyStart = firm.financialYearStart
        if (fyStart == null) {
            throw new IllegalStateException("Cannot calculate financial year: Financial Year Start not configured in firm settings. Please set it (typically 1 April).")
        }

        int startMonth = fyStart.monthValue
        int startDay = fyStart.dayOfMonth

        int year = date.year
        if (date.monthValue < startMonth || (date.monthValue == startMonth && date.dayOfMonth < startDay)) {
            year--
        }

        int nextYear = year + 1
        return "${year}-${String.format('%02d', nextYear % 100)}"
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
        // FY end follows the firm's configured start (default 1 April), like calculateFinancialYear.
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

        // Atomic batch update: close all transactions in FY (single UPDATE statement)
        int txnsClosed = transactionRepository.closeFinancialYear(financialYear)

        // Atomic batch update: close all expenses in FY (single UPDATE statement)
        int expensesClosed = expenseRepository.closeFinancialYear(financialYear)

        // Atomic batch update: close all income rows in FY (editing after close would silently alter the
        // historical P&L — IncomeService already respects closedAt, so this flips the switch).
        int incomesClosed = incomeRepository.closeFinancialYear(financialYear)

        // Phase 5: post closing journals that roll the P&L into Retained Earnings and
        // close Drawings into Capital. After this, I/E accounts show zero balance for
        // the closed FY, equity accounts carry forward.
        postClosingJournals(financialYear, fyEndDate)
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
    //   1. Transfer net profit (Income − Expense) to Retained Earnings:
    //        Dr Income accounts (each balance)      ─┐
    //                                                ├─ Dr sum = net income
    //        Cr Expense accounts (each balance)     ─┘
    //        Cr Retained Earnings (net profit, if positive) / Dr if net loss
    //   2. Close Drawings into Capital:
    //        Dr Capital A/c
    //        Cr Drawings A/c
    //
    // Idempotent via sourceRef "fyClose:${fy}" and "fyDrawings:${fy}".
    private void postClosingJournals(String financialYear, LocalDate fyEndDate) {
        def pnl = ledgerReportService.getProfitAndLoss(fyStart(financialYear), fyEndDate)
        def retained = findSystemAccount("Retained Earnings")
        def capital  = findSystemAccount("Capital A/c")
        def drawings = findSystemAccount("Drawings A/c")
        if (retained == null || capital == null || drawings == null) {
            throw new IllegalStateException(
                "Cannot close FY ${financialYear}: chart of accounts missing Retained Earnings / Capital A/c / Drawings A/c. " +
                "Seed the chart of accounts and retry."
            )
        }

        // 1. Close I/E into Retained Earnings
        def closingLines = []
        pnl.income  .each { closingLines << journalService.debit (it.account, it.balance) }
        pnl.expenses.each { closingLines << journalService.credit(it.account, it.balance) }
        BigDecimal netProfit = pnl.netProfit as BigDecimal
        if (netProfit.signum() > 0) {
            closingLines << journalService.credit(retained, netProfit)
        } else if (netProfit.signum() < 0) {
            closingLines << journalService.debit(retained, netProfit.abs())
        }
        if (closingLines.size() >= 2) {
            journalService.post(
                com.trading.app.entity.ledger.VoucherType.JOURNAL,
                fyEndDate,
                "FY ${financialYear} closing: P&L → Retained Earnings",
                closingLines, null, "fyClose:${financialYear}" as String, financialYear
            )
        }

        // 2. Close Drawings into Capital (if drawings non-zero)
        BigDecimal drawingsBalance = ledgerReportService.accountBalance(
            drawings, LocalDate.of(1900,1,1), fyEndDate)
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
    }

    private LocalDate fyEnd(String fy) {
        return fyStart(fy).plusYears(1).minusDays(1)
    }

    private LocalDate fyStart(String fy) {
        int startYear = Integer.parseInt(fy.split('-')[0])
        FirmSettings firm = firmSettingsService.getSettings()
        LocalDate configStart = firm?.financialYearStart ?: LocalDate.of(startYear, 4, 1)
        return LocalDate.of(startYear, configStart.monthValue, configStart.dayOfMonth)
    }

    private com.trading.app.entity.account.Account findSystemAccount(String name) {
        accountRepository.findAll().find { it.isSystem && it.accountHolderName == name }
    }

    /**
     * Create an adjustment entry for a closed FY.
     * Used for corrections/reversals after financial year is locked.
     * Marked clearly as an adjustment so it appears separately in reports.
     * @param party Required: the party this adjustment affects (buyer/supplier being corrected)
     * @throws IllegalStateException if FY not closed, amount invalid, or party null
     */
    @Transactional
    Transaction createAdjustmentEntry(String financialYear, String description, BigDecimal amount, com.trading.app.entity.party.Party party) {
        // Validate party
        if (party == null) {
            throw new IllegalStateException("Adjustment entry requires party (buyer/supplier being corrected)")
        }

        // Validate amount
        if (amount == null || amount <= 0.0G) {
            throw new IllegalStateException("Adjustment amount must be positive, got: $amount")
        }
        if (amount > 99999999.0G) {
            throw new IllegalStateException("Adjustment amount exceeds maximum allowed: $amount")
        }

        // Validate FY is closed
        List<String> closedYears = getClosedFinancialYears()
        if (!closedYears.contains(financialYear)) {
            throw new IllegalStateException("Cannot create adjustment: financial year $financialYear is not closed. Closed years: ${closedYears}")
        }

        // Validate description (trim and check for empty/spaces)
        String trimmedDesc = description?.trim() ?: ""
        if (trimmedDesc.isEmpty()) {
            throw new IllegalStateException("Adjustment description required (cannot be blank or whitespace-only)")
        }

        // Create a special CASH_ONLY adjustment transaction marked with prefix
        // Type: PURCHASE for debits (corrections reducing sales), SALE for credits (adding back)
        def adjustment = new Transaction(
            invoiceNumber: "ADJ-${financialYear}-${System.currentTimeMillis().toString()[-6..-1]}",
            party: party,  // Required: the party this adjustment affects
            type: com.trading.app.entity.ledger.TransactionType.PURCHASE,  // Correction type: debits reduce revenue
            transactionCategory: com.trading.app.entity.ledger.TransactionCategory.CASH_ONLY,
            // Transaction derives amount from quantity × rate on save, so book it as 1 × amount.
            quantity: 1.0G,
            rate: amount,
            amount: amount,
            remarks: "ADJUSTMENT (FY ${financialYear}): ${trimmedDesc}",
            financialYear: financialYear,
            closedAt: new Date()  // Mark as part of closed FY
        )

        return transactionRepository.save(adjustment)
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

    /** Financial years that have data, have fully ended and are not closed yet — oldest first. */
    @Transactional(readOnly = true)
    List<String> getClosableFinancialYears() {
        LocalDate today = LocalDate.now()
        return financialYearStates().findAll { !it.value && today.isAfter(fyEnd(it.key)) }.keySet().sort()
    }

    /** financialYear → true if any transaction, expense or income row of that year is closed. */
    private Map<String, Boolean> financialYearStates() {
        Map<String, Boolean> closedByYear = [:]
        [transactionRepository, expenseRepository, incomeRepository].each { repo ->
            repo.findFinancialYearClosedFlags().each { Object[] row ->
                String fy = row[0] as String
                closedByYear[fy] = (closedByYear[fy] ?: false) || (row[1] as Boolean)
            }
        }
        return closedByYear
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
        if (user == null || user.role != "FIRM") {
            throw new AccessDeniedException("Only firm users can close their own financial year")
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
