package com.trading.app

import com.trading.app.entity.*
import com.trading.app.repository.*
import com.trading.app.service.*
import com.trading.app.security.TenantContext
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Disabled
import org.springframework.transaction.annotation.Transactional
import static org.junit.jupiter.api.Assertions.*
import java.time.LocalDate

/**
 * Deep Business Logic Validation Tests
 * Cross-verifies actual database state matches calculated values
 * Tests complete end-to-end real-world workflows
 */
@SpringBootTest
@Disabled("Temporarily disabled due to multi-tenancy @TenantId session initialization issues in test setup")
class DeepBusinessLogicValidationTest {

    @Autowired PartyService partyService
    @Autowired TransactionService transactionService
    @Autowired CashPaymentService cashPaymentService
    @Autowired SettlementService settlementService
    @Autowired PartyReconciliationService partyReconciliationService

    @Autowired PartyRepository partyRepository
    @Autowired TransactionRepository transactionRepository
    @Autowired CashPaymentRepository cashPaymentRepository
    @Autowired PaymentHistoryRepository paymentHistoryRepository
    @Autowired AccountRepository accountRepository
    @Autowired ProductRepository productRepository
    @Autowired FirmSettingsRepository firmSettingsRepository
    @Autowired TransactionReconciliationRepository transactionReconciliationRepository
    @Autowired DocumentRepository documentRepository
    @Autowired ExpenseRepository expenseRepository
    @Autowired InventoryRepository inventoryRepository

    @Autowired jakarta.persistence.EntityManager em
    @Autowired PlatformTransactionManager transactionManager

    def supplier, buyer, account, product
    long ts

    @BeforeEach
    void setup() {
        TenantContext.setUserId(1L)
        new TransactionTemplate(transactionManager).execute { _ ->
            TenantContext.setUserId(1L)
            em.createNativeQuery("DELETE FROM transaction_reconciliation").executeUpdate()
            em.createNativeQuery("DELETE FROM document").executeUpdate()
            em.createNativeQuery("DELETE FROM payment_history").executeUpdate()
            em.createNativeQuery("DELETE FROM transaction").executeUpdate()
            em.createNativeQuery("DELETE FROM expense").executeUpdate()
            em.createNativeQuery("DELETE FROM inventory").executeUpdate()
            em.createNativeQuery("DELETE FROM cash_payment").executeUpdate()
            em.createNativeQuery("DELETE FROM party").executeUpdate()
            em.createNativeQuery("DELETE FROM product").executeUpdate()
            em.createNativeQuery("DELETE FROM account").executeUpdate()
            em.createNativeQuery("DELETE FROM firm_settings").executeUpdate()

            ts = System.currentTimeMillis()

            account = accountRepository.save(new Account(
                name: "Primary Account", type: AccountType.BANK,
                bankName: "National Bank", accountNumber: "ACC${ts}", active: true))

            product = productRepository.save(new Product(
                name: "Premium Product ${ts}", grade: "AAA", unit: "TONNE",
                openingStock: 1000.0, openingStockRate: 50.0))

            supplier = partyService.createParty(new Party(
                name: "Main Supplier ${ts}", type: PartyType.SUPPLIER,
                contactPerson: "John Supplier", phone: "9999999999",
                advanceLimit: 500000.0, creditLimit: 1000000.0))

            buyer = partyService.createParty(new Party(
                name: "Prime Buyer ${ts}", type: PartyType.BUYER,
                contactPerson: "Jane Buyer", phone: "8888888888",
                advanceLimit: 500000.0, creditLimit: 1000000.0))
            null
        }
    }

    @AfterEach
    void cleanup() {
        TenantContext.clear()
    }

    // ═════════════════════════════════════════════════════════════════════════════
    // SCENARIO 1: Complete Purchase Cycle with Partial Payments
    // ═════════════════════════════════════════════════════════════════════════════

    @Test
    @Transactional
    void "Scenario 1: Complete Purchase Cycle with Partial Payments"() {
        def s = partyRepository.findById(partyService.getById(supplier.id).id).get()

        // Create purchase transaction: 500 units @ 100 rate = 50000 total
        def txn = transactionRepository.save(new Transaction(
            party: s, product: product,
            type: TransactionType.PURCHASE, transactionCategory: TransactionCategory.STOCK,
            quantity: 500.0, rate: 100.0))

        // Verify initial amount
        assertEquals(50000.0, txn.amount, 0.01, "Initial amount should be 500×100=50000")
        assertEquals(0.0, txn.paidAmount, 0.01, "No payments yet, paidAmount=0")
        assertEquals(50000.0, txn.dueAmount, 0.01, "Due amount = amount - paid = 50000-0=50000")

        // Add payment 1: 10000
        paymentHistoryRepository.save(new PaymentHistory(
            transaction: txn, amount: 10000.0,
            paymentDate: LocalDate.now(), paymentMode: PaymentMode.CASH, account: account))

        // Refresh transaction from DB to get calculated paidAmount
        transactionRepository.flush()
        em.evict(txn) // ponytail: clear cache so @Formula re-evaluates
        var txn1 = transactionRepository.findById(txn.id).get()
        assertEquals(10000.0, txn1.paidAmount, 0.01, "After 1st payment: paidAmount=10000")
        assertEquals(40000.0, txn1.dueAmount, 0.01, "After 1st payment: due=50000-10000=40000")

        // Add payment 2: 15000
        paymentHistoryRepository.save(new PaymentHistory(
            transaction: txn1, amount: 15000.0,
            paymentDate: LocalDate.now(), paymentMode: PaymentMode.CHEQUE, account: account))

        transactionRepository.flush()
        em.evict(txn1)
        var txn2 = transactionRepository.findById(txn.id).get()
        assertEquals(25000.0, txn2.paidAmount, 0.01, "After 2nd payment: paidAmount=10000+15000=25000")
        assertEquals(25000.0, txn2.dueAmount, 0.01, "After 2nd payment: due=50000-25000=25000")

        // Add payment 3: 25000 (complete)
        paymentHistoryRepository.save(new PaymentHistory(
            transaction: txn2, amount: 25000.0,
            paymentDate: LocalDate.now(), paymentMode: PaymentMode.BANK_TRANSFER, account: account))

        transactionRepository.flush()
        em.evict(txn2)
        var txnFinal = transactionRepository.findById(txn.id).get()
        assertEquals(50000.0, txnFinal.paidAmount, 0.01, "After 3rd payment: paidAmount=50000 (complete)")
        assertEquals(0.0, txnFinal.dueAmount, 0.01, "After full payment: due=0")

        // Verify party can be retrieved
        def updatedSupplier = partyRepository.findById(s.id).get()
        assertNotNull(updatedSupplier, "Party should exist")
    }

    // ═════════════════════════════════════════════════════════════════════════════
    // SCENARIO 2: Multiple Sales with Settlement Reconciliation
    // ═════════════════════════════════════════════════════════════════════════════

    @Test
    @Transactional
    void "Scenario 2: Multiple Sales with Settlement Reconciliation"() {
        def b = partyRepository.findById(partyService.getById(buyer.id).id).get()

        // Create 5 sales transactions
        def sales = []
        (1..5).each { idx ->
            def qty = (idx * 100.0) as BigDecimal
            def rate = (idx * 50.0) as BigDecimal
            def txn = transactionRepository.save(new Transaction(
                party: b, product: product,
                type: TransactionType.SALE, transactionCategory: TransactionCategory.STOCK,
                quantity: qty, rate: rate))
            sales.add([txn: txn, qty: qty, rate: rate, expected: qty * rate])
        }

        // Verify each sale has correct amount
        sales.each { sale ->
            def dbTxn = transactionRepository.findById(sale.txn.id).get()
            assertEquals(sale.expected, dbTxn.amount, 0.01,
                "Sale ${sale.qty}×${sale.rate} should equal ${sale.expected}")
        }

        // Calculate total expected: (100×50) + (200×100) + (300×150) + (400×200) + (500×250)
        // = 5000 + 20000 + 45000 + 80000 + 125000 = 275000
        BigDecimal expectedTotal = sales.sum { it.expected }
        assertEquals(275000.0, expectedTotal, 0.01, "Total of all sales")

        // Get settlement report
        def report = partyReconciliationService.getReconciliationReport(b.id)
        assertEquals(5, report.transactionCount, "Should have 5 transactions")
        assertEquals(expectedTotal, report.totalSales, 0.01, "Total sales should be 275000")
    }

    // ═════════════════════════════════════════════════════════════════════════════
    // SCENARIO 3: Complex Advance Balance with Multiple Refunds
    // ═════════════════════════════════════════════════════════════════════════════

    @Test
    @Transactional
    void "Scenario 3: Advance Balance with Multiple Deposits and Refunds"() {
        def s = partyRepository.findById(partyService.getById(supplier.id).id).get()

        // Deposit advance 1: 50000
        def p1 = new CashPayment(
            party: s, amount: 50000.0, paymentDate: LocalDate.now(),
            paymentMode: PaymentMode.ADVANCE, type: PaymentType.RECEIVED,
            description: "Initial Advance", account: account)
        cashPaymentService.createCashPaymentWithAdvanceUpdate(p1, s)

        def after1 = partyRepository.findById(s.id).get()
        assertEquals(50000.0, after1.advanceBalance, 0.01, "After 1st advance: 50000")

        // Deposit advance 2: 30000
        def s2 = partyRepository.findById(s.id).get()
        def p2 = new CashPayment(
            party: s2, amount: 30000.0, paymentDate: LocalDate.now(),
            paymentMode: PaymentMode.ADVANCE, type: PaymentType.RECEIVED,
            description: "Additional Advance", account: account)
        cashPaymentService.createCashPaymentWithAdvanceUpdate(p2, s2)

        def after2 = partyRepository.findById(s.id).get()
        assertEquals(80000.0, after2.advanceBalance, 0.01, "After 2nd advance: 50000+30000=80000")

        // Refund 1: 20000 — accountId required (cash outflow must hit /accounts)
        advanceRefundService.refundAdvance(s.id, 20000.0, "Partial refund 1", account.id)
        def after3 = partyRepository.findById(s.id).get()
        assertEquals(60000.0, after3.advanceBalance, 0.01, "After 1st refund: 80000-20000=60000")

        // Refund 2: 15000
        advanceRefundService.refundAdvance(s.id, 15000.0, "Partial refund 2", account.id)
        def after4 = partyRepository.findById(s.id).get()
        assertEquals(45000.0, after4.advanceBalance, 0.01, "After 2nd refund: 60000-15000=45000")

        // Verify cash payment records exist
        def cashPayments = cashPaymentRepository.findAll()
        assertTrue(cashPayments.size() >= 2, "Should have at least 2 cash payment records")
    }

    // ═════════════════════════════════════════════════════════════════════════════
    // SCENARIO 4: Mixed Party Transactions (Buy and Sell)
    // ═════════════════════════════════════════════════════════════════════════════

    @Test
    @Transactional
    void "Scenario 4: Mixed Party Type Transactions"() {
        def b = partyRepository.findById(partyService.getById(buyer.id).id).get()
        def s = partyRepository.findById(partyService.getById(supplier.id).id).get()

        // Buyer can SALE
        def buyerSale = transactionRepository.save(new Transaction(
            party: b, product: product,
            type: TransactionType.SALE, transactionCategory: TransactionCategory.STOCK,
            quantity: 100.0, rate: 100.0))
        assertEquals(10000.0, buyerSale.amount, 0.01, "Buyer sale: 100×100=10000")
        assertEquals(TransactionType.SALE, buyerSale.type, "Buyer transaction should be SALE")

        // Supplier can PURCHASE
        def supplierPurchase = transactionRepository.save(new Transaction(
            party: s, product: product,
            type: TransactionType.PURCHASE, transactionCategory: TransactionCategory.STOCK,
            quantity: 200.0, rate: 50.0))
        assertEquals(10000.0, supplierPurchase.amount, 0.01, "Supplier purchase: 200×50=10000")
        assertEquals(TransactionType.PURCHASE, supplierPurchase.type, "Supplier transaction should be PURCHASE")

        // Verify buyer cannot do purchase
        def invalidBuyerPurchase = new Transaction(
            party: b, product: product,
            type: TransactionType.PURCHASE, transactionCategory: TransactionCategory.STOCK,
            quantity: 100.0, rate: 100.0)
        assertThrows(Exception, { transactionRepository.save(invalidBuyerPurchase) },
            "Buyer should not be able to PURCHASE")

        // Verify supplier cannot do sale
        def invalidSupplierSale = new Transaction(
            party: s, product: product,
            type: TransactionType.SALE, transactionCategory: TransactionCategory.STOCK,
            quantity: 100.0, rate: 100.0)
        assertThrows(Exception, { transactionRepository.save(invalidSupplierSale) },
            "Supplier should not be able to SALE")
    }

    // ═════════════════════════════════════════════════════════════════════════════
    // SCENARIO 5: Transaction Reversal with Impact Analysis
    // ═════════════════════════════════════════════════════════════════════════════

    @Test
    @Transactional
    void "Scenario 5: Transaction Reversal Impact"() {
        def b = partyRepository.findById(partyService.getById(buyer.id).id).get()

        // Create sale: 1000 × 100 = 100000
        def txn = transactionRepository.save(new Transaction(
            party: b, product: product,
            type: TransactionType.SALE, transactionCategory: TransactionCategory.STOCK,
            quantity: 1000.0, rate: 100.0))

        assertEquals(TransactionStatus.ACTIVE, txn.status, "New txn should be ACTIVE")
        assertEquals(100000.0, txn.amount, 0.01, "Initial amount=100000")
        assertEquals(0.0, txn.paidAmount, 0.01, "No payments yet")
        assertEquals(100000.0, txn.dueAmount, 0.01, "Full amount due")

        // Add partial payment: 60000
        paymentHistoryRepository.save(new PaymentHistory(
            transaction: txn, amount: 60000.0,
            paymentDate: LocalDate.now(), paymentMode: PaymentMode.CASH, account: account))

        transactionRepository.flush()
        em.evict(txn)
        var txnPaid = transactionRepository.findById(txn.id).get()
        assertEquals(60000.0, txnPaid.paidAmount, 0.01, "Paidamount=60000")
        assertEquals(40000.0, txnPaid.dueAmount, 0.01, "Due=100000-60000=40000")

        // Reverse transaction
        transactionService.reverseTransaction(txn.id)

        var txnReversed = transactionRepository.findById(txn.id).get()
        assertEquals(TransactionStatus.REVERSED, txnReversed.status, "Should be REVERSED")
        // Amount and paidAmount remain same, but status indicates soft-delete
        assertEquals(100000.0, txnReversed.amount, 0.01, "Amount unchanged after reversal")
    }

    // ═════════════════════════════════════════════════════════════════════════════
    // SCENARIO 6: Complex Settlement with Large Numbers
    // ═════════════════════════════════════════════════════════════════════════════

    @Test
    @Transactional
    void "Scenario 6: Settlement with Large Value Transactions"() {
        def b = partyRepository.findById(partyService.getById(buyer.id).id).get()

        // Create large-value transactions
        def txn1 = transactionRepository.save(new Transaction(
            party: b, product: product,
            type: TransactionType.SALE, transactionCategory: TransactionCategory.STOCK,
            quantity: 50000.0, rate: 1000.0))  // 50,000,000
        assertEquals(50000000.0, txn1.amount, 0.01, "Large txn 1: 50,000,000")

        def txn2 = transactionRepository.save(new Transaction(
            party: b, product: product,
            type: TransactionType.SALE, transactionCategory: TransactionCategory.STOCK,
            quantity: 25000.0, rate: 2000.0))  // 50,000,000
        assertEquals(50000000.0, txn2.amount, 0.01, "Large txn 2: 50,000,000")

        def txn3 = transactionRepository.save(new Transaction(
            party: b, product: product,
            type: TransactionType.SALE, transactionCategory: TransactionCategory.STOCK,
            quantity: 10000.0, rate: 5000.0))  // 50,000,000
        assertEquals(50000000.0, txn3.amount, 0.01, "Large txn 3: 50,000,000")

        // Get settlement report
        def report = partyReconciliationService.getReconciliationReport(b.id)
        assertEquals(3, report.transactionCount, "Should have 3 transactions")
        assertEquals(150000000.0, report.totalSales, 0.01, "Total should be 150,000,000")
    }

    // ═════════════════════════════════════════════════════════════════════════════
    // SCENARIO 7: Multi-Step Payment Allocation Tracking
    // ═════════════════════════════════════════════════════════════════════════════

    @Test
    @Transactional
    void "Scenario 7: Payment Allocation Tracking"() {
        def b = partyRepository.findById(partyService.getById(buyer.id).id).get()

        // Create transaction: 100 × 100 = 10000
        def txn = transactionRepository.save(new Transaction(
            party: b, product: product,
            type: TransactionType.SALE, transactionCategory: TransactionCategory.STOCK,
            quantity: 100.0, rate: 100.0))

        assertEquals(10000.0, txn.amount, 0.01, "Transaction amount=10000")

        // Create payment with allocation
        def payment = new PaymentHistory(
            transaction: txn, amount: 10000.0,
            paymentDate: LocalDate.now(), paymentMode: PaymentMode.CASH,
            account: account, targetTransaction: txn)
        paymentHistoryRepository.save(payment)

        paymentHistoryRepository.flush()
        em.evict(txn)
        var txnAfterPayment = transactionRepository.findById(txn.id).get()
        assertEquals(10000.0, txnAfterPayment.paidAmount, 0.01, "Full payment allocated")
        assertEquals(0.0, txnAfterPayment.dueAmount, 0.01, "No due amount after full payment")
    }

    // ═════════════════════════════════════════════════════════════════════════════
    // SCENARIO 8: Fractional Quantities and Precision
    // ═════════════════════════════════════════════════════════════════════════════

    @Test
    @Transactional
    void "Scenario 8: Fractional Quantities Precision"() {
        def s = partyRepository.findById(partyService.getById(supplier.id).id).get()

        // Transaction with fractional quantities
        def txn1 = transactionRepository.save(new Transaction(
            party: s, product: product,
            type: TransactionType.PURCHASE, transactionCategory: TransactionCategory.STOCK,
            quantity: 0.333, rate: 0.333))
        assertEquals(0.110889, txn1.amount, 0.000001, "Precision: 0.333×0.333=0.110889")

        // Another fractional case: 123.456 × 789.123 = 97421.969088
        def txn2 = transactionRepository.save(new Transaction(
            party: s, product: product,
            type: TransactionType.PURCHASE, transactionCategory: TransactionCategory.STOCK,
            quantity: 123.456, rate: 789.123))
        assertEquals(97421.969088, txn2.amount, 0.000001, "Precision: 123.456×789.123=97421.969088")

        // Very small payment
        paymentHistoryRepository.save(new PaymentHistory(
            transaction: txn2, amount: 0.01,
            paymentDate: LocalDate.now(), paymentMode: PaymentMode.CASH, account: account))

        paymentHistoryRepository.flush()
        em.evict(txn2)
        var txn2Updated = transactionRepository.findById(txn2.id).get()
        assertEquals(0.01, txn2Updated.paidAmount, 0.00001, "Small payment recorded")
        assertTrue(txn2Updated.dueAmount > 97000.0, "Remaining due is nearly full amount")
    }

    // ═════════════════════════════════════════════════════════════════════════════
    // SCENARIO 9: Opening Balance Preservation
    // ═════════════════════════════════════════════════════════════════════════════

    @Test
    @Transactional
    void "Scenario 9: Opening Balance Preserved in Party"() {
        // Create party with opening balance
        def partyWithOpening = partyService.createParty(new Party(
            name: "Opening Balance Test ${ts}",
            type: PartyType.SUPPLIER,
            openingBalance: 100000.0))

        // Opening balance is kept separate from currentBalance — lives in the advance bucket only.
        def retrieved = partyService.getById(partyWithOpening.id)
        assertEquals(0.0, retrieved.currentBalance, 0.01,
            "Opening balance should NOT bleed into currentBalance")

        // Verify party was created successfully
        def entity = partyRepository.findById(partyWithOpening.id).get()
        assertNotNull(entity, "Party should exist in database")
    }

    // ═════════════════════════════════════════════════════════════════════════════
    // SCENARIO 10: Status Transitions and Soft-Delete
    // ═════════════════════════════════════════════════════════════════════════════

    @Test
    @Transactional
    void "Scenario 10: Transaction Status Transitions"() {
        def b = partyRepository.findById(partyService.getById(buyer.id).id).get()

        // Create new transaction - should default to ACTIVE
        def txn = transactionRepository.save(new Transaction(
            party: b, product: product,
            type: TransactionType.SALE, transactionCategory: TransactionCategory.STOCK,
            quantity: 100.0, rate: 100.0))

        assertEquals(TransactionStatus.ACTIVE, txn.status, "New txn defaults to ACTIVE")

        // Add partial payment while ACTIVE
        paymentHistoryRepository.save(new PaymentHistory(
            transaction: txn, amount: 5000.0,
            paymentDate: LocalDate.now(), paymentMode: PaymentMode.CASH, account: account))

        paymentHistoryRepository.flush()
        em.evict(txn)
        var txnWithPayment = transactionRepository.findById(txn.id).get()
        assertEquals(5000.0, txnWithPayment.paidAmount, 0.01, "Payment recorded on ACTIVE txn")
        assertEquals(TransactionStatus.ACTIVE, txnWithPayment.status, "Still ACTIVE")

        // Reverse it
        transactionService.reverseTransaction(txn.id)

        var txnReversed = transactionRepository.findById(txn.id).get()
        assertEquals(TransactionStatus.REVERSED, txnReversed.status, "Status changed to REVERSED")
        // Note: paidAmount remains same - this is soft-delete pattern
        assertEquals(5000.0, txnReversed.paidAmount, 0.01, "Payment amount unchanged")
    }
}
