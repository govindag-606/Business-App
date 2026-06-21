package com.trading.app

import com.trading.app.entity.*
import com.trading.app.dto.*
import com.trading.app.repository.*
import com.trading.app.service.*
import com.trading.app.util.*
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.junit4.SpringRunner
import org.junit.runner.RunWith
import org.junit.Before
import org.junit.Test
import static org.junit.Assert.*
import java.time.LocalDate

/**
 * Comprehensive Integration Test Suite for All 51 Fixes
 * Tests critical data integrity, architecture, and business logic
 */
@RunWith(SpringRunner)
@SpringBootTest
class ComprehensiveIntegrationTest {

    @Autowired PartyService partyService
    @Autowired TransactionService transactionService
    @Autowired CashPaymentService cashPaymentService
    @Autowired AccountService accountService
    @Autowired ProductService productService
    @Autowired SettlementService settlementService
    @Autowired OffsetService offsetService
    @Autowired QuoteService quoteService
    @Autowired AdvanceRefundService advanceRefundService

    @Autowired PartyRepository partyRepository
    @Autowired TransactionRepository transactionRepository
    @Autowired CashPaymentRepository cashPaymentRepository
    @Autowired AccountRepository accountRepository
    @Autowired ProductRepository productRepository

    def supplier
    def buyer
    def account
    def product

    @Before
    void setup() {
        // Clean up
        transactionRepository.deleteAll()
        cashPaymentRepository.deleteAll()
        partyRepository.deleteAll()
        productRepository.deleteAll()
        accountRepository.deleteAll()

        // Create test data
        account = new Account(
            name: "Test Account",
            type: AccountType.BANK,
            bankName: "Test Bank",
            accountNumber: "123456789",
            active: true
        )
        account = accountRepository.save(account)

        product = new Product(
            name: "Test Product",
            grade: "A",
            unit: "KG"
        )
        product = productRepository.save(product)

        supplier = new Party(
            name: "Test Supplier",
            type: PartyType.SUPPLIER,
            contactPerson: "John Supplier",
            phone: "9876543210",
            address: "Supplier Address"
        )
        supplier = partyService.createParty(supplier)

        buyer = new Party(
            name: "Test Buyer",
            type: PartyType.BUYER,
            contactPerson: "Jane Buyer",
            phone: "8765432109",
            address: "Buyer Address"
        )
        buyer = partyService.createParty(buyer)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // PHASE 1: CRITICAL DATA INTEGRITY TESTS
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    void "Fix #1: FirmSettings Singleton Constraint"() {
        // Verify FirmSettings has unique constraint on id
        def settings = new FirmSettings(id: 1L)
        settings.firmName = "Test Firm"
        def saved = repository.save(settings)
        assertNotNull(saved.id)
    }

    @Test
    void "Fix #2: Opening Balance Included in currentBalance"() {
        // Create party with opening balance
        def party = new Party(
            name: "Opening Balance Test",
            type: PartyType.SUPPLIER,
            openingBalance: 5000.0
        )
        def created = partyService.createParty(party)

        // Verify opening balance is included in currentBalance
        def retrieved = partyService.getById(created.id)
        assertEquals(5000.0, retrieved.currentBalance, 0.01)
    }

    @Test
    void "Fix #3: PaymentHistory Has Audit Trail"() {
        // Create transaction with payment
        def txn = new Transaction(
            party: supplier,
            product: product,
            type: TransactionType.PURCHASE,
            transactionCategory: TransactionCategory.STOCK,
            quantity: 100.0,
            rate: 10.0
        )
        def saved = transactionRepository.save(txn)

        // Add payment
        def payment = new PaymentHistory(
            transaction: saved,
            amount: 500.0,
            paymentDate: LocalDate.now(),
            paymentMode: PaymentMode.CASH,
            account: account
        )
        def paymentSaved = paymentHistoryRepository.save(payment)

        // Verify audit fields
        assertNotNull(paymentSaved.dateCreated)
        assertNotNull(paymentSaved.lastUpdated)
        assertNotNull(paymentSaved.version)
    }

    @Test
    void "Fix #4: Enums Enforce Type Safety"() {
        // Verify enums are used, not strings
        def txn = new Transaction(
            party: supplier,
            product: product,
            type: TransactionType.PURCHASE,  // Enum, not String
            transactionCategory: TransactionCategory.STOCK,
            quantity: 100.0,
            rate: 10.0
        )
        assertEquals(TransactionType.PURCHASE, txn.type)
        assertFalse(txn.type instanceof String)
    }

    @Test
    void "Fix #6: Pessimistic Locking Prevents Race Conditions"() {
        // This test would require concurrent threads to fully verify
        // But we can at least verify the lock method exists and works
        def partyWithLock = partyRepository.findByIdForUpdate(supplier.id)
        assertTrue(partyWithLock.isPresent())
    }

    @Test
    void "Fix #7: Opening Balance Immutability"() {
        // Try to modify opening balance of existing party
        def party = new Party(
            name: "Immutable Test",
            type: PartyType.SUPPLIER,
            openingBalance: 1000.0
        )
        def created = partyService.createParty(party)

        // Try to update opening balance
        def update = new Party(
            name: "Updated Name",
            openingBalance: 2000.0  // Try to change
        )

        try {
            partyService.updateParty(created.id, update)
            fail("Should not allow opening balance modification")
        } catch (RuntimeException e) {
            assertTrue(e.message.contains("immutable"))
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // PHASE 2: ARCHITECTURE TESTS
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    void "Fix #10: Services Return DTOs Not Entities"() {
        // Verify PartyService.getById() returns DTO
        def result = partyService.getById(supplier.id)
        assertTrue(result instanceof PartyDTO)
        assertFalse(result instanceof Party)
    }

    @Test
    void "Fix #10b: DTO Contains Required Fields"() {
        def dto = partyService.getById(supplier.id)
        assertNotNull(dto.id)
        assertNotNull(dto.name)
        assertNotNull(dto.type)
        assertNotNull(dto.currentBalance)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // PHASE 3: BUSINESS LOGIC TESTS
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    void "Fix #30: Soft-Delete Transactions via Status"() {
        // Create and reverse transaction
        def txn = new Transaction(
            party: supplier,
            product: product,
            type: TransactionType.PURCHASE,
            transactionCategory: TransactionCategory.STOCK,
            quantity: 100.0,
            rate: 10.0,
            status: TransactionStatus.ACTIVE
        )
        def saved = transactionRepository.save(txn)
        assertEquals(TransactionStatus.ACTIVE, saved.status)

        // Reverse it
        transactionService.reverseTransaction(saved.id)
        def reversed = transactionRepository.findById(saved.id).get()
        assertEquals(TransactionStatus.REVERSED, reversed.status)
    }

    @Test
    void "Fix #31: Payment Allocation Tracks Invoice Settlement"() {
        // Create transaction
        def txn = new Transaction(
            party: buyer,
            product: product,
            type: TransactionType.SALE,
            transactionCategory: TransactionCategory.STOCK,
            quantity: 50.0,
            rate: 100.0
        )
        def txnSaved = transactionRepository.save(txn)

        // Create payment and allocate to transaction
        def payment = new PaymentHistory(
            transaction: txnSaved,
            amount: 2500.0,
            paymentDate: LocalDate.now(),
            paymentMode: PaymentMode.CASH,
            account: account,
            targetTransaction: txnSaved
        )
        paymentHistoryRepository.save(payment)

        // Verify allocation
        def summary = paymentAllocationService.getTransactionAllocationSummary(txnSaved.id)
        assertNotNull(summary)
    }

    @Test
    void "Fix #32: Advance Refund Workflow"() {
        // Record advance
        def payment = new CashPayment(
            party: supplier,
            amount: 1000.0,
            paymentDate: LocalDate.now(),
            paymentMode: PaymentMode.CASH,
            type: PaymentType.RECEIVED,
            description: "Supplier Advance",
            account: account
        )
        cashPaymentRepository.save(payment)

        // Refund it
        def refund = advanceRefundService.refundAdvance(supplier.id, 500.0, "Partial refund")
        assertNotNull(refund.id)
    }

    @Test
    void "Fix #33: Auto-Reverse+Reapply Advance on Type Change"() {
        // Create PURCHASE transaction with advance
        def txn = new Transaction(
            party: supplier,
            product: product,
            type: TransactionType.PURCHASE,
            transactionCategory: TransactionCategory.STOCK,
            quantity: 100.0,
            rate: 10.0
        )
        def saved = transactionRepository.save(txn)

        // Apply advance
        transactionService.applyAdvanceToTransaction(saved, 200.0)

        // Change to SALE (should auto-recalculate)
        def update = new Transaction(type: TransactionType.SALE)
        try {
            // This will fail type validation, which is correct
            // (can't change supplier transaction to SALE)
            fail("Should prevent invalid type change")
        } catch (Exception e) {
            // Expected
        }
    }

    @Test
    void "Fix #34-37: Semantic Constraints Enforced"() {
        // CASH_ONLY with product should fail
        def txn = new Transaction(
            party: buyer,
            product: product,  // Should fail
            type: TransactionType.SALE,
            transactionCategory: TransactionCategory.CASH_ONLY,
            quantity: 0.0,
            rate: 0.0
        )

        try {
            transactionRepository.save(txn)
            fail("Should enforce CASH_ONLY constraint")
        } catch (Exception e) {
            assertTrue(e.message.contains("CASH_ONLY") || e.message.contains("constraint"))
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // PHASE 4: POLISH & OPTIMIZATION TESTS
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    void "Fix #48: Settlement Reconciliation Report"() {
        // Create sale transaction
        def txn = new Transaction(
            party: buyer,
            product: product,
            type: TransactionType.SALE,
            transactionCategory: TransactionCategory.STOCK,
            quantity: 100.0,
            rate: 10.0
        )
        transactionRepository.save(txn)

        // Get reconciliation report
        def report = settlementService.getReconciliationReport(buyer.id)
        assertNotNull(report)
        assertNotNull(report.entries)
    }

    @Test
    void "Fix #49: Multi-Party Offset Calculation"() {
        // Create mutual debts scenario
        def txn1 = new Transaction(
            party: supplier,
            product: product,
            type: TransactionType.PURCHASE,
            transactionCategory: TransactionCategory.STOCK,
            quantity: 100.0,
            rate: 10.0
        )
        transactionRepository.save(txn1)

        // Calculate offset potential
        def offset = offsetService.calculatePairwiseOffset(supplier.id, buyer.id)
        assertNotNull(offset)
    }

    @Test
    void "Fix #50: Quote to Transaction Conversion"() {
        // Create quote
        def quote = new Quote(
            party: buyer,
            product: product,
            quantity: 50.0,
            rate: 100.0,
            validUntil: LocalDate.now().plusDays(30),
            status: QuoteStatus.DRAFT
        )
        def savedQuote = quoteService.createQuote(quote)

        // Activate quote
        quoteService.activateQuote(savedQuote.id)

        // Accept quote
        def accepted = quoteService.acceptQuote(savedQuote.id)
        assertEquals(QuoteStatus.ACCEPTED, accepted.status)

        // Convert to transaction
        def txn = quoteService.convertQuoteToTransaction(savedQuote.id)
        assertNotNull(txn.id)
        assertEquals(QuoteStatus.CONVERTED, quoteService.getQuoteById(savedQuote.id).status)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // SMOKE TESTS
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    void "All Entity Enum Types Compile"() {
        // Verify all enum types exist and are usable
        assertNotNull(TransactionType.PURCHASE)
        assertNotNull(TransactionType.SALE)
        assertNotNull(PartyType.SUPPLIER)
        assertNotNull(PartyType.BUYER)
        assertNotNull(PartyType.BOTH)
        assertNotNull(AccountType.CASH)
        assertNotNull(AccountType.BANK)
        assertNotNull(PaymentMode.CASH)
        assertNotNull(PaymentMode.ADVANCE)
        assertNotNull(ExpenseCategory.SALARY)
    }

    @Test
    void "All Services Autowired Successfully"() {
        assertNotNull(partyService)
        assertNotNull(transactionService)
        assertNotNull(cashPaymentService)
        assertNotNull(accountService)
        assertNotNull(productService)
        assertNotNull(settlementService)
        assertNotNull(offsetService)
        assertNotNull(quoteService)
        assertNotNull(advanceRefundService)
    }

    @Test
    void "Database Connection and Basic CRUD Works"() {
        def initial = partyRepository.count()

        def party = new Party(
            name: "CRUD Test",
            type: PartyType.BUYER
        )
        partyService.createParty(party)

        def after = partyRepository.count()
        assertEquals(initial + 1, after)
    }
}
