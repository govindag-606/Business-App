package com.trading.app.service

import com.trading.app.entity.ledger.Transaction
import com.trading.app.entity.Expense
import com.trading.app.entity.FirmSettings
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
     */
    String calculateFinancialYear(LocalDate date) {
        FirmSettings firm = firmSettingsService.getSettings()
        if (firm == null) return null

        LocalDate fyStart = firm.financialYearStart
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
     */
    @Transactional
    void closeFinancialYear(String financialYear) {
        // Validate FY format (e.g., "2024-25")
        if (!financialYear.matches(/\d{4}-\d{2}/)) {
            throw new IllegalArgumentException("Invalid financial year format: $financialYear. Expected format: YYYY-YY")
        }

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
     */
    @Transactional
    Transaction createAdjustmentEntry(String financialYear, String description, BigDecimal amount) {
        // Validate FY is closed
        FirmSettings firm = firmSettingsService.getSettings()
        String latestClosedFy = getClosedFinancialYears().max()
        if (!latestClosedFy || financialYear > latestClosedFy) {
            throw new IllegalStateException("Cannot create adjustment: financial year $financialYear is not closed")
        }

        // Create a special CASH_ONLY adjustment transaction marked with prefix
        def adjustment = new Transaction(
            invoiceNumber: "ADJ-${financialYear}-${System.currentTimeMillis().toString()[-6..-1]}",
            type: com.trading.app.entity.ledger.TransactionType.SALE,  // Direction doesn't matter for adjustments
            transactionCategory: com.trading.app.entity.TransactionCategory.CASH_ONLY,
            amount: amount,
            remarks: "ADJUSTMENT: $description",
            financialYear: financialYear,
            closedAt: new Date()  // Mark as part of closed FY
        )

        return transactionRepository.save(adjustment)
    }

    /**
     * List all closed financial years (sorted newest first).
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
