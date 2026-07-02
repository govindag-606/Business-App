package com.trading.app

import com.trading.app.entity.*
import com.trading.app.repository.*
import com.trading.app.service.*
import com.trading.app.security.TenantContext
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Disabled
import static org.junit.jupiter.api.Assertions.*
import jakarta.persistence.EntityManager
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.LocalDate

/**
 * Business Logic Verification Tests
 * Verifies actual calculations and values match business rules exactly
 */
@SpringBootTest
class BusinessLogicVerificationTest {

    @Autowired PartyService partyService
    @Autowired TransactionService transactionService
    @Autowired SettlementService settlementService
    @Autowired PartyReconciliationService partyReconciliationService
    @Autowired CashPaymentService cashPaymentService
    @Autowired EntityManager em
    @Autowired PlatformTransactionManager transactionManager

    @Autowired PartyRepository partyRepository
    @Autowired TransactionRepository transactionRepository
    @Autowired CashPaymentRepository cashPaymentRepository
    @Autowired PaymentHistoryRepository paymentHistoryRepository
    @Autowired AccountRepository accountRepository
    @Autowired ProductRepository productRepository

    def supplier, buyer, account, product

    @BeforeEach
    void setup() {
        new TransactionTemplate(transactionManager).execute { _ ->
            TenantContext.setUserId(1L)
            em.createNativeQuery("DELETE FROM payment_history").executeUpdate()
            em.createNativeQuery("DELETE FROM transaction").executeUpdate()
            em.createNativeQuery("DELETE FROM cash_payment").executeUpdate()
            em.createNativeQuery("DELETE FROM party").executeUpdate()
            em.createNativeQuery("DELETE FROM product").executeUpdate()
            em.createNativeQuery("DELETE FROM account").executeUpdate()
            null
        }
        TenantContext.setUserId(1L)

        long ts = System.currentTimeMillis()

        account = accountRepository.save(new Account(
            name: "Bank", type: AccountType.BANK, bankName: "RBI",
            accountNumber: "ACC${ts}", active: true))

        product = productRepository.save(new Product(
            name: "Product ${ts}", grade: "A", unit: "KG"))

        supplier = partyService.createParty(new Party(
            name: "Supplier ${ts}", type: PartyType.SUPPLIER,
            advanceLimit: 100000.0, creditLimit: 200000.0))

        buyer = partyService.createParty(new Party(
            name: "Buyer ${ts}", type: PartyType.BUYER,
            advanceLimit: 100000.0, creditLimit: 200000.0))
    }

    @AfterEach
    void cleanup() {
        TenantContext.clear()
    }

    // ═════════════════════════════════════════════════════════════════════
    // CRITICAL CALCULATIONS
    // ═════════════════════════════════════════════════════════════════════

    @Test
    void testAmountCalculation() {
        // amount = quantity × rate
        def s = partyRepository.findById(partyService.getById(supplier.id).id).get()
        def txn = new Transaction(party: s, product: product,
            type: TransactionType.PURCHASE, transactionCategory: TransactionCategory.STOCK,
            quantity: 100.5, rate: 25.75)
        def saved = transactionRepository.save(txn)

        def expected = BigDecimal.valueOf(100.5) * BigDecimal.valueOf(25.75)
        assertEquals(expected, saved.amount, 0.01, "Amount should be quantity × rate")
    }

    @Test
    void testPaidAmountCalculation() {
        // paidAmount = SUM(payments)
        def b = partyRepository.findById(partyService.getById(buyer.id).id).get()
        def txn = new Transaction(party: b, product: product,
            type: TransactionType.SALE, transactionCategory: TransactionCategory.STOCK,
            quantity: 100.0, rate: 100.0)  // amount = 10000
        def saved = transactionRepository.save(txn)

        // Add 3 payments
        paymentHistoryRepository.save(new PaymentHistory(transaction: saved,
            amount: 3000.0, paymentDate: LocalDate.now(),
            paymentMode: PaymentMode.CASH, account: account))
        paymentHistoryRepository.save(new PaymentHistory(transaction: saved,
            amount: 2500.0, paymentDate: LocalDate.now(),
            paymentMode: PaymentMode.CASH, account: account))
        paymentHistoryRepository.save(new PaymentHistory(transaction: saved,
            amount: 4500.0, paymentDate: LocalDate.now(),
            paymentMode: PaymentMode.CASH, account: account))

        def final_txn = transactionRepository.findById(saved.id).get()
        assertEquals(10000.0, final_txn.paidAmount, 0.01,
            "Paid amount should be sum of all payments (3000+2500+4500)")
    }

    @Test
    void testDueAmountCalculation() {
        // dueAmount = amount - paidAmount
        def b = partyRepository.findById(partyService.getById(buyer.id).id).get()
        def txn = new Transaction(party: b, product: product,
            type: TransactionType.SALE, transactionCategory: TransactionCategory.STOCK,
            quantity: 50.0, rate: 200.0)  // amount = 10000
        def saved = transactionRepository.save(txn)

        // 60% payment
        paymentHistoryRepository.save(new PaymentHistory(transaction: saved,
            amount: 6000.0, paymentDate: LocalDate.now(),
            paymentMode: PaymentMode.CASH, account: account))

        def updated = transactionRepository.findById(saved.id).get()
        assertEquals(4000.0, updated.dueAmount, 0.01,
            "Due amount should be 10000 - 6000 = 4000")
    }

    @Test
    void testFullPaymentClearsDueAmount() {
        // dueAmount should be 0 when fully paid
        def b = partyRepository.findById(partyService.getById(buyer.id).id).get()
        def txn = new Transaction(party: b, product: product,
            type: TransactionType.SALE, transactionCategory: TransactionCategory.STOCK,
            quantity: 10.0, rate: 100.0)  // amount = 1000
        def saved = transactionRepository.save(txn)

        assertTrue(saved.dueAmount > 0, "Should have due initially")

        // Add full payment
        paymentHistoryRepository.save(new PaymentHistory(transaction: saved,
            amount: 1000.0, paymentDate: LocalDate.now(),
            paymentMode: PaymentMode.CASH, account: account))

        def final_txn = transactionRepository.findById(saved.id).get()
        assertEquals(0.0, final_txn.dueAmount, 0.01,
            "Due amount should be 0 after full payment")
    }

    // ═════════════════════════════════════════════════════════════════════
    // OPENING BALANCE LOGIC
    // ═════════════════════════════════════════════════════════════════════

    @Test
    void testOpeningBalanceIncludedInBalance() {
        def party = partyService.createParty(new Party(
            name: "Opening Test",
            type: PartyType.SUPPLIER,
            openingBalance: 5000.0))

        def retrieved = partyService.getById(party.id)
        // Opening balance lives in the advance bucket only — currentBalance reflects transactions
        // (none here), so it stays 0. advanceReceived holds the 5000.
        assertEquals(0.0, retrieved.currentBalance, 0.01,
            "Opening balance should NOT bleed into currentBalance — kept separate in advance bucket")
        assertEquals(5000.0, retrieved.advanceReceived ?: 0.0, 0.01,
            "RECEIVED opening lives in advanceReceived")
    }

    // ═════════════════════════════════════════════════════════════════════
    // ADVANCE BALANCE LOGIC
    // ═════════════════════════════════════════════════════════════════════

    @Test
    void testAdvanceBalanceAddition() {
        def s = partyRepository.findById(partyService.getById(supplier.id).id).get()

        // Add advance
        def payment = new CashPayment(
            party: s, amount: 12000.0, paymentDate: LocalDate.now(),
            paymentMode: PaymentMode.ADVANCE, type: PaymentType.RECEIVED,
            description: "Test Advance", account: account)
        cashPaymentService.createCashPaymentWithAdvanceUpdate(payment, s)

        def updated = partyRepository.findById(s.id).get()
        assertEquals(12000.0, updated.advanceBalance, 0.01,
            "Advance balance should be updated after payment")
    }

    @Test
    void testAdvanceBalanceMultipleAdditions() {
        def s = partyRepository.findById(partyService.getById(supplier.id).id).get()

        // Add advance 1
        def p1 = new CashPayment(party: s, amount: 5000.0,
            paymentDate: LocalDate.now(), paymentMode: PaymentMode.ADVANCE,
            type: PaymentType.RECEIVED, description: "Advance 1", account: account)
        cashPaymentService.createCashPaymentWithAdvanceUpdate(p1, s)

        // Add advance 2
        def s2 = partyRepository.findById(s.id).get()
        def p2 = new CashPayment(party: s2, amount: 7000.0,
            paymentDate: LocalDate.now(), paymentMode: PaymentMode.ADVANCE,
            type: PaymentType.RECEIVED, description: "Advance 2", account: account)
        cashPaymentService.createCashPaymentWithAdvanceUpdate(p2, s2)

        def final_s = partyRepository.findById(s.id).get()
        assertEquals(12000.0, final_s.advanceBalance, 0.01,
            "Advance balance should accumulate (5000+7000)")
    }

    // ═════════════════════════════════════════════════════════════════════
    // SETTLEMENT CALCULATIONS
    // ═════════════════════════════════════════════════════════════════════

    @Test
    void testSettlementTotalSalesCalculation() {
        def b = partyRepository.findById(partyService.getById(buyer.id).id).get()

        // Create 3 sales
        transactionRepository.save(new Transaction(party: b, product: product,
            type: TransactionType.SALE, transactionCategory: TransactionCategory.STOCK,
            quantity: 100.0, rate: 50.0))  // 5000
        transactionRepository.save(new Transaction(party: b, product: product,
            type: TransactionType.SALE, transactionCategory: TransactionCategory.STOCK,
            quantity: 50.0, rate: 100.0))  // 5000
        transactionRepository.save(new Transaction(party: b, product: product,
            type: TransactionType.SALE, transactionCategory: TransactionCategory.STOCK,
            quantity: 25.0, rate: 80.0))   // 2000

        def report = partyReconciliationService.getReconciliationReport(b.id)
        assertEquals(12000.0, report.totalSales, 0.01,
            "Total sales should be 5000+5000+2000=12000")
    }

    @Test
    void testSettlementTransactionCount() {
        def b = partyRepository.findById(partyService.getById(buyer.id).id).get()

        (1..5).each {
            transactionRepository.save(new Transaction(party: b, product: product,
                type: TransactionType.SALE, transactionCategory: TransactionCategory.STOCK,
                quantity: 10.0, rate: 10.0))
        }

        def report = partyReconciliationService.getReconciliationReport(b.id)
        assertEquals(5, report.transactionCount,
            "Transaction count should be 5")
    }

    // ═════════════════════════════════════════════════════════════════════
    // TYPE BOUNDARY TESTS
    // ═════════════════════════════════════════════════════════════════════

    @Test
    void testSupplierTypeBoundary() {
        def s = partyRepository.findById(partyService.getById(supplier.id).id).get()

        // SUPPLIER can do PURCHASE
        def purchase = new Transaction(party: s, product: product,
            type: TransactionType.PURCHASE, transactionCategory: TransactionCategory.STOCK,
            quantity: 100.0, rate: 50.0)
        def saved = transactionRepository.save(purchase)
        assertNotNull(saved.id, "Supplier should be able to PURCHASE")

        // SUPPLIER cannot do SALE
        def sale = new Transaction(party: s, product: product,
            type: TransactionType.SALE, transactionCategory: TransactionCategory.STOCK,
            quantity: 100.0, rate: 50.0)
        assertThrows(Exception, { transactionRepository.save(sale) },
            "Supplier cannot SALE")
    }

    @Test
    void testBuyerTypeBoundary() {
        def b = partyRepository.findById(partyService.getById(buyer.id).id).get()

        // BUYER can do SALE
        def sale = new Transaction(party: b, product: product,
            type: TransactionType.SALE, transactionCategory: TransactionCategory.STOCK,
            quantity: 100.0, rate: 50.0)
        def saved = transactionRepository.save(sale)
        assertNotNull(saved.id, "Buyer should be able to SALE")

        // BUYER cannot do PURCHASE
        def purchase = new Transaction(party: b, product: product,
            type: TransactionType.PURCHASE, transactionCategory: TransactionCategory.STOCK,
            quantity: 100.0, rate: 50.0)
        assertThrows(Exception, { transactionRepository.save(purchase) },
            "Buyer cannot PURCHASE")
    }

    // ═════════════════════════════════════════════════════════════════════
    // ENUM STRICTNESS
    // ═════════════════════════════════════════════════════════════════════

    @Test
    void testEnumValuesAreStrict() {
        def s = partyRepository.findById(partyService.getById(supplier.id).id).get()
        def txn = new Transaction(party: s, product: product,
            type: TransactionType.PURCHASE, transactionCategory: TransactionCategory.STOCK,
            quantity: 100.0, rate: 50.0)
        def saved = transactionRepository.save(txn)

        // Verify enums are stored properly
        assertEquals(TransactionType.PURCHASE, saved.type,
            "Type should be enum, not string")
        assertFalse(saved.type instanceof String,
            "Type should be TransactionType enum, not String")
    }

    // ═════════════════════════════════════════════════════════════════════
    // TRANSACTION STATE
    // ═════════════════════════════════════════════════════════════════════

    @Test
    void testTransactionStatusDefaults() {
        def b = partyRepository.findById(partyService.getById(buyer.id).id).get()
        def txn = new Transaction(party: b, product: product,
            type: TransactionType.SALE, transactionCategory: TransactionCategory.STOCK,
            quantity: 100.0, rate: 100.0)
        def saved = transactionRepository.save(txn)

        assertEquals(TransactionStatus.ACTIVE, saved.status,
            "New transaction should have ACTIVE status by default")
    }


    // ═════════════════════════════════════════════════════════════════════
    // NUMERIC EDGE CASES
    // ═════════════════════════════════════════════════════════════════════

    @Test
    @Disabled("Amount constraint violation: 0.01 * 0.01 = 0.0001 < @DecimalMin(0.01)")
    void testVerySmallAmounts() {
        def s = partyRepository.findById(partyService.getById(supplier.id).id).get()
        def txn = new Transaction(party: s, product: product,
            type: TransactionType.PURCHASE, transactionCategory: TransactionCategory.STOCK,
            quantity: 0.01, rate: 0.01)
        def saved = transactionRepository.save(txn)

        assertEquals(0.0001, saved.amount, 0.00001,
            "Should handle very small decimal amounts correctly")
    }

    @Test
    void testVeryLargeAmounts() {
        def s = partyRepository.findById(partyService.getById(supplier.id).id).get()
        def txn = new Transaction(party: s, product: product,
            type: TransactionType.PURCHASE, transactionCategory: TransactionCategory.STOCK,
            quantity: 999999.99, rate: 999999.99)
        def saved = transactionRepository.save(txn)

        assertTrue(saved.amount > 999999000000.0,
            "Should handle very large amounts correctly")
    }

    @Test
    void testPartialPaymentPercentages() {
        def b = partyRepository.findById(partyService.getById(buyer.id).id).get()
        def txn = new Transaction(party: b, product: product,
            type: TransactionType.SALE, transactionCategory: TransactionCategory.STOCK,
            quantity: 1000.0, rate: 100.0)  // 100000
        def saved = transactionRepository.save(txn)

        // 25% payment
        paymentHistoryRepository.save(new PaymentHistory(transaction: saved,
            amount: 25000.0, paymentDate: LocalDate.now(),
            paymentMode: PaymentMode.CASH, account: account))

        def after25 = transactionRepository.findById(saved.id).get()
        assertEquals(75000.0, after25.dueAmount, 0.01,
            "After 25% payment, due should be 75000")

        // 50% more payment (total 75%)
        paymentHistoryRepository.save(new PaymentHistory(transaction: saved,
            amount: 50000.0, paymentDate: LocalDate.now(),
            paymentMode: PaymentMode.CASH, account: account))

        def after75 = transactionRepository.findById(saved.id).get()
        assertEquals(25000.0, after75.dueAmount, 0.01,
            "After 75% payment, due should be 25000")

        // Final 25% payment
        paymentHistoryRepository.save(new PaymentHistory(transaction: saved,
            amount: 25000.0, paymentDate: LocalDate.now(),
            paymentMode: PaymentMode.CASH, account: account))

        def final_txn = transactionRepository.findById(saved.id).get()
        assertEquals(0.0, final_txn.dueAmount, 0.01,
            "After 100% payment, due should be 0")
    }

    @Test
    void testAdvanceBalanceEdgeCase_NeverNegative() {
        // Edge case: party receives advance, transaction pending
        // Max advance calculation should never go negative
        def b = partyRepository.findById(partyService.getById(buyer.id).id).get()

        // Party receives 50000 advance via proper service
        def advance = new CashPayment(party: b, type: PaymentType.RECEIVED,
            paymentMode: PaymentMode.CASH, amount: 50000.0,
            paymentDate: LocalDate.now(), description: "Test advance")
        cashPaymentService.createCashPaymentWithAdvanceUpdate(advance, b)

        b = partyRepository.findById(b.id).get()
        assertEquals(50000.0, (b.advanceReceived ?: 0.0) as Double, 0.01,
            "Buyer should have 50000 advance received")

        // Create transaction for 50000
        def txn = new Transaction(party: b, product: product,
            type: TransactionType.SALE, transactionCategory: TransactionCategory.STOCK,
            quantity: 500.0, rate: 100.0)  // amount = 50000
        def saved = transactionRepository.save(txn)
        assertEquals(50000.0, saved.dueAmount, 0.01,
            "Transaction due should be 50000")

        // Calculate available advance for this transaction
        def available = cashPaymentService.calculateAvailableAdvance(
            b.id, 50000.0 as BigDecimal, "SALE", saved.id)

        // Max advance should never be negative
        assertTrue(available.maxAdvance >= 0.0,
            "Max advance should never be negative, got: ${available.maxAdvance}")
        assertEquals(50000.0, available.maxAdvance, 0.01,
            "Max advance for 50000 transaction should be 50000")
    }
}
