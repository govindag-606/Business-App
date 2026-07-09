package com.trading.app.service

import com.trading.app.entity.ledger.Transaction
import com.trading.app.entity.Expense
import com.trading.app.entity.FirmSettings
import com.trading.app.entity.party.Party
import com.trading.app.repository.TransactionRepository
import com.trading.app.repository.ExpenseRepository
import com.trading.app.repository.FirmSettingsRepository
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.time.YearMonth

@Service
@Transactional
class FinancialYearService {

    @Autowired TransactionRepository transactionRepository
    @Autowired ExpenseRepository expenseRepository
    @Autowired FirmSettingsRepository firmSettingsRepository
    @Autowired FirmSettingsService firmSettingsService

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
     * Close a financial year: mark all transactions and expenses in that FY as locked.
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

        // Parse FY to check it's not in future
        String[] parts = financialYear.split('-')
        int fyStartYear = Integer.parseInt(parts[0])
        int fyEndYear = Integer.parseInt('20' + parts[1])

        LocalDate today = LocalDate.now()
        LocalDate fyEndDate = LocalDate.of(fyEndYear, 3, 31)  // FY ends on 31 March
        if (today.isBefore(fyEndDate)) {
            throw new IllegalArgumentException("Cannot close future financial year $financialYear. Current date: $today")
        }

        // Check if already closed
        List<String> closedYears = getClosedFinancialYears()
        if (closedYears.contains(financialYear)) {
            throw new IllegalStateException("Financial year $financialYear is already closed")
        }

        // TODO: Add permission check here. Only admin/firm owner can close FYs
        // Long userId = TenantContext.getUserId()
        // FirmSettings firm = firmSettingsService.getSettings()
        // if (firm.ownerUserId != userId) throw new SecurityException("Only firm owner can close FYs")

        // Close all transactions in this FY
        transactionRepository.findAll()
            .findAll { it.financialYear == financialYear && it.closedAt == null }
            .each { txn ->
                txn.closedAt = new Date()
                transactionRepository.save(txn)
            }

        // Close all expenses in this FY
        expenseRepository.findAll()
            .findAll { it.financialYear == financialYear && it.closedAt == null }
            .each { exp ->
                exp.closedAt = new Date()
                expenseRepository.save(exp)
            }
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
            transactionCategory: com.trading.app.entity.TransactionCategory.CASH_ONLY,
            amount: amount,
            remarks: "ADJUSTMENT (FY ${financialYear}): ${trimmedDesc}",
            financialYear: financialYear,
            closedAt: new Date()  // Mark as part of closed FY
        )

        return transactionRepository.save(adjustment)
    }

    /**
     * List all closed financial years (sorted newest first).
     * NOTE: Performance O(n) where n = total transactions + expenses.
     * For datasets < 100K records, acceptable. For production > 1M, recommend caching or DB view.
     * TODO: Add @Cacheable or create DB view: SELECT DISTINCT financialYear FROM transaction WHERE closedAt IS NOT NULL
     */
    List<String> getClosedFinancialYears() {
        Set<String> closedYears = new LinkedHashSet<>()

        transactionRepository.findAll()
            .findAll { it.closedAt != null && it.financialYear != null }
            .collect { it.financialYear }
            .unique()
            .each { closedYears.add(it) }

        expenseRepository.findAll()
            .findAll { it.closedAt != null && it.financialYear != null }
            .collect { it.financialYear }
            .unique()
            .each { closedYears.add(it) }

        return closedYears.sort().reverse()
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
            .sum { it.amount ?: 0.0G } ?: 0.0G

        BigDecimal grossProfit = totalSales - totalPurchases
        BigDecimal netProfit = grossProfit - totalExpenses

        return new ClosedYearSummaryDTO(
            financialYear: financialYear,
            totalSales: totalSales,
            totalPurchases: totalPurchases,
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
  Total Expenses:    ₹$totalExpenses
  Net Profit:        ₹$netProfit
  Closed At:         $closedAt
        """.stripIndent()
    }
}
