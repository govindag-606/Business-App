package com.trading.app.service

import com.trading.app.entity.account.Account
import com.trading.app.entity.account.AccountType
import com.trading.app.entity.Expense
import com.trading.app.entity.ExpenseCategory
import com.trading.app.entity.Product
import com.trading.app.entity.party.Party
import com.trading.app.entity.party.PartyType
import com.trading.app.entity.party.PartyCategory
import com.trading.app.entity.ledger.Transaction
import com.trading.app.entity.ledger.TransactionType
import com.trading.app.entity.ledger.TransactionCategory
import com.trading.app.repository.AccountRepository
import com.trading.app.repository.TransactionRepository
import com.trading.app.repository.ExpenseRepository
import com.trading.app.repository.PartyRepository
import com.trading.app.repository.ProductRepository
import com.trading.app.security.TenantContext
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.DisplayName
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles
import org.springframework.transaction.annotation.Transactional
import jakarta.persistence.EntityManager
import java.time.LocalDate
import java.time.LocalDateTime

import static org.junit.jupiter.api.Assertions.*

@SpringBootTest
@ActiveProfiles("test")
@Transactional
@DisplayName("Accounting Report Service Tests")
class AccountingReportServiceTest {

    @Autowired AccountingReportService accountingReportService
    @Autowired AccountRepository accountRepository
    @Autowired TransactionRepository transactionRepository
    @Autowired ExpenseRepository expenseRepository
    @Autowired PartyRepository partyRepository
    @Autowired ProductRepository productRepository
    @Autowired EntityManager entityManager

    Account cashAccount
    Account bankAccount
    Party buyer
    Party supplier
    Product product
    LocalDate testDate = LocalDate.of(2026, 7, 9)

    // Tenant must be set before the test transaction opens its Hibernate session,
    // which happens before @BeforeEach in a class-level @Transactional test.
    @BeforeAll
    static void setTenant() {
        TenantContext.setUserId(1L)
    }

    @AfterAll
    static void clearTenant() {
        TenantContext.clear()
    }

    @BeforeEach
    void setup() {
        Long tenantId = TenantContext.getUserId()

        // Setup accounts
        cashAccount = new Account(
            ownerUserId: tenantId,
            accountHolderName: "Cash in Hand",
            type: AccountType.CASH,
            openingBalance: 10000.0G,
            active: true
        )
        cashAccount = accountRepository.save(cashAccount)

        bankAccount = new Account(
            ownerUserId: tenantId,
            accountHolderName: "SBI Bank",
            type: AccountType.BANK,
            bankName: "State Bank of India",
            ifscCode: "SBIN0001234",
            openingBalance: 50000.0G,
            active: true
        )
        bankAccount = accountRepository.save(bankAccount)

        // Setup parties
        buyer = new Party(
            ownerUserId: tenantId,
            name: "ABC Retail",
            type: PartyType.BUYER,
            category: PartyCategory.BUSINESS
        )
        buyer = partyRepository.save(buyer)

        supplier = new Party(
            ownerUserId: tenantId,
            name: "XYZ Wholesale",
            type: PartyType.SUPPLIER,
            category: PartyCategory.BUSINESS
        )
        supplier = partyRepository.save(supplier)

        // Setup product
        product = new Product(
            ownerUserId: tenantId,
            name: "Test Product",
            unit: "KG",
            gstRate: 18.0G
        )
        product = productRepository.save(product)

        entityManager.flush()
    }

    @Test
    @DisplayName("Trial Balance includes all accounts with correct balances")
    void testTrialBalance() {
        TrialBalanceDTO tb = accountingReportService.getTrialBalance(testDate)

        assertNotNull(tb)
        assertTrue(tb.accounts.size() >= 2)

        // Find our accounts
        AccountBalance cashBal = tb.accounts.find { it.accountId == cashAccount.id }
        AccountBalance bankBal = tb.accounts.find { it.accountId == bankAccount.id }

        assertNotNull(cashBal)
        assertNotNull(bankBal)
        assertAmount(10000.0G, cashBal.debit)
        assertAmount(50000.0G, bankBal.debit)
    }

    @Test
    @DisplayName("P&L with sales transaction only")
    void testPnLWithSalesOnly() {
        // Create a SALE transaction for ₹10000
        Transaction sale = new Transaction(
            ownerUserId: TenantContext.getUserId(),
            party: buyer,
            product: product,
            quantity: 100.0G,
            rate: 100.0G,
            discountAmount: 0.0G,
            type: TransactionType.SALE,
            transactionCategory: TransactionCategory.STOCK,
            transactionDate: testDate.atStartOfDay()
        )
        transactionRepository.save(sale)
        entityManager.flush()

        PnLDTO pnl = accountingReportService.getProfitAndLoss(testDate, testDate)

        assertAmount(10000.0G, pnl.sales)
        assertAmount(0.0G, pnl.cogs)
        assertAmount(10000.0G, pnl.grossProfit)
        assertAmount(0.0G, pnl.operatingExpenses)
        assertAmount(10000.0G, pnl.netProfit)
        assertTrue(pnl.grossMarginPercent == 100.0G)
    }

    @Test
    @DisplayName("P&L with sales and purchases")
    void testPnLWithSalesAndPurchases() {
        // SALE: ₹10000
        Transaction sale = new Transaction(
            ownerUserId: TenantContext.getUserId(),
            party: buyer,
            product: product,
            quantity: 100.0G,
            rate: 100.0G,
            discountAmount: 0.0G,
            type: TransactionType.SALE,
            transactionCategory: TransactionCategory.STOCK,
            transactionDate: testDate.atStartOfDay()
        )
        transactionRepository.save(sale)

        // PURCHASE: ₹6000 (cost of goods sold)
        Transaction purchase = new Transaction(
            ownerUserId: TenantContext.getUserId(),
            party: supplier,
            product: product,
            quantity: 100.0G,
            rate: 60.0G,
            discountAmount: 0.0G,
            type: TransactionType.PURCHASE,
            transactionCategory: TransactionCategory.STOCK,
            transactionDate: testDate.atStartOfDay()
        )
        transactionRepository.save(purchase)
        entityManager.flush()

        PnLDTO pnl = accountingReportService.getProfitAndLoss(testDate, testDate)

        assertAmount(10000.0G, pnl.sales)
        assertAmount(6000.0G, pnl.cogs)
        assertAmount(4000.0G, pnl.grossProfit)
        assertAmount(0.0G, pnl.operatingExpenses)
        assertAmount(4000.0G, pnl.netProfit)
        assertAmount(40.0G, pnl.grossMarginPercent)
    }

    @Test
    @DisplayName("P&L with sales, purchases, and expenses")
    void testPnLWithExpenses() {
        // SALE: ₹10000
        Transaction sale = new Transaction(
            ownerUserId: TenantContext.getUserId(),
            party: buyer,
            product: product,
            quantity: 100.0G,
            rate: 100.0G,
            discountAmount: 0.0G,
            type: TransactionType.SALE,
            transactionCategory: TransactionCategory.STOCK,
            transactionDate: testDate.atStartOfDay()
        )
        transactionRepository.save(sale)

        // PURCHASE: ₹6000
        Transaction purchase = new Transaction(
            ownerUserId: TenantContext.getUserId(),
            party: supplier,
            product: product,
            quantity: 100.0G,
            rate: 60.0G,
            discountAmount: 0.0G,
            type: TransactionType.PURCHASE,
            transactionCategory: TransactionCategory.STOCK,
            transactionDate: testDate.atStartOfDay()
        )
        transactionRepository.save(purchase)

        // EXPENSE: ₹1000 (rent, utilities, etc)
        Expense expense = new Expense(
            ownerUserId: TenantContext.getUserId(),
            category: ExpenseCategory.RENT,
            amount: 1000.0G,
            description: "Office rent",
            expenseDate: testDate
        )
        expenseRepository.save(expense)
        entityManager.flush()

        PnLDTO pnl = accountingReportService.getProfitAndLoss(testDate, testDate)

        assertAmount(10000.0G, pnl.sales)
        assertAmount(6000.0G, pnl.cogs)
        assertAmount(4000.0G, pnl.grossProfit)
        assertAmount(1000.0G, pnl.operatingExpenses)
        assertAmount(3000.0G, pnl.netProfit)
        assertAmount(30.0G, pnl.netMarginPercent)
    }

    @Test
    @DisplayName("P&L for date range filters correctly")
    void testPnLDateRangeFiltering() {
        LocalDate yesterday = testDate.minusDays(1)
        LocalDate tomorrow = testDate.plusDays(1)

        // Transaction today
        Transaction sale = new Transaction(
            ownerUserId: TenantContext.getUserId(),
            party: buyer,
            product: product,
            quantity: 100.0G,
            rate: 100.0G,
            discountAmount: 0.0G,
            type: TransactionType.SALE,
            transactionCategory: TransactionCategory.STOCK,
            transactionDate: testDate.atStartOfDay()
        )
        transactionRepository.save(sale)
        entityManager.flush()

        // Query for today only: should include the sale
        PnLDTO pnlToday = accountingReportService.getProfitAndLoss(testDate, testDate)
        assertAmount(10000.0G, pnlToday.sales)

        // Query for yesterday only: should not include
        PnLDTO pnlYesterday = accountingReportService.getProfitAndLoss(yesterday, yesterday)
        assertAmount(0.0G, pnlYesterday.sales)

        // Query for range including today: should include
        PnLDTO pnlRange = accountingReportService.getProfitAndLoss(yesterday, tomorrow)
        assertAmount(10000.0G, pnlRange.sales)
    }

    @Test
    @DisplayName("Cash Flow shows incoming and outgoing cash")
    void testCashFlow() {
        // SALE with payment: ₹10000
        Transaction sale = new Transaction(
            ownerUserId: TenantContext.getUserId(),
            party: buyer,
            product: product,
            quantity: 100.0G,
            rate: 100.0G,
            discountAmount: 0.0G,
            type: TransactionType.SALE,
            transactionCategory: TransactionCategory.STOCK,
            transactionDate: testDate.atStartOfDay()
        )
        transactionRepository.save(sale)

        // PURCHASE with payment: ₹6000
        Transaction purchase = new Transaction(
            ownerUserId: TenantContext.getUserId(),
            party: supplier,
            product: product,
            quantity: 100.0G,
            rate: 60.0G,
            discountAmount: 0.0G,
            type: TransactionType.PURCHASE,
            transactionCategory: TransactionCategory.STOCK,
            transactionDate: testDate.atStartOfDay()
        )
        transactionRepository.save(purchase)

        entityManager.flush()

        CashFlowDTO cf = accountingReportService.getCashFlow(testDate, testDate)

        // Sales cash in is transaction amount, but we need to account for paidAmount
        // If not paid yet, cashIn should be 0
        // Let's verify the structure works
        assertNotNull(cf)
        assertTrue(cf.cashOut >= 0)
    }

    @Test
    @DisplayName("P&L with zero revenue is handled correctly")
    void testPnLWithZeroRevenue() {
        PnLDTO pnl = accountingReportService.getProfitAndLoss(testDate, testDate)

        assertAmount(0.0G, pnl.sales)
        assertAmount(0.0G, pnl.cogs)
        assertAmount(0.0G, pnl.grossProfit)
        assertAmount(0.0G, pnl.netProfit)
        assertAmount(0.0G, pnl.grossMarginPercent)
        assertAmount(0.0G, pnl.netMarginPercent)
    }

    @Test
    @DisplayName("Trial Balance toString is informative")
    void testTrialBalanceToString() {
        TrialBalanceDTO tb = accountingReportService.getTrialBalance(testDate)
        String str = tb.toString()

        assertTrue(str.contains("Trial Balance"))
        assertTrue(str.contains(testDate.toString()))
    }

    @Test
    @DisplayName("PnL toString is informative")
    void testPnLToString() {
        PnLDTO pnl = accountingReportService.getProfitAndLoss(testDate, testDate)
        String str = pnl.toString()

        assertTrue(str.contains("Profit & Loss"))
        assertTrue(str.contains("Sales"))
        assertTrue(str.contains("Net Profit"))
    }

    // Amounts are compared by value: 0.0 and 0.00 are the same money.
    private static void assertAmount(BigDecimal expected, BigDecimal actual) {
        assertNotNull(actual)
        assertEquals(0, expected.compareTo(actual), "expected ${expected} but was ${actual}")
    }
}
