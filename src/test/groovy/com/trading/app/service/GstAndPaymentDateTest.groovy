package com.trading.app.service

import com.trading.app.controller.TransactionController
import com.trading.app.entity.Product
import com.trading.app.entity.account.Account
import com.trading.app.entity.account.AccountCategory
import com.trading.app.entity.account.AccountType
import com.trading.app.entity.ledger.Transaction
import com.trading.app.entity.ledger.TransactionType
import com.trading.app.entity.party.Party
import com.trading.app.entity.party.PartyType
import com.trading.app.exception.ValidationException
import com.trading.app.repository.AccountRepository
import com.trading.app.repository.JournalEntryRepository
import com.trading.app.repository.PartyRepository
import com.trading.app.repository.ProductRepository
import com.trading.app.security.TenantContext
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.ui.ExtendedModelMap

import java.time.LocalDate
import java.time.LocalDateTime

import static org.junit.jupiter.api.Assertions.assertEquals
import static org.junit.jupiter.api.Assertions.assertThrows

/**
 * GST is computed once (product rate × taxable value) and the same figure reaches the journal and
 * the printed invoice; a later payment carries the date the money actually moved.
 */
@SpringBootTest
class GstAndPaymentDateTest {

    @Autowired TransactionService transactionService
    @Autowired PartyService partyService
    @Autowired TransactionController transactionController
    @Autowired LedgerReportService ledgerReportService
    @Autowired PartyLedgerAccountService partyLedgerAccountService
    @Autowired ChartOfAccountsSeeder chartOfAccountsSeeder
    @Autowired AccountRepository accountRepository
    @Autowired PartyRepository partyRepository
    @Autowired ProductRepository productRepository
    @Autowired JournalEntryRepository journalEntryRepository
    @Autowired EntityManager em
    @Autowired PlatformTransactionManager transactionManager

    Account bank
    Product product
    Party supplier
    Party buyer

    @BeforeEach
    void setup() {
        TenantContext.setUserId(1L)
        new TransactionTemplate(transactionManager).execute { _ ->
            ['transaction_reconciliation', 'document', 'payment_history', 'journal_line', 'journal_entry',
             'invoice_line_item', 'transaction', 'expense', 'inventory', 'cash_payment', 'party', 'product', 'account']
                .each { em.createNativeQuery("DELETE FROM ${it}" as String).executeUpdate() }
            null
        }
        chartOfAccountsSeeder.ensureSeededForCurrentTenant()
        long ts = System.nanoTime()
        bank = accountRepository.save(new Account(accountHolderName: "Bank ${ts}", type: AccountType.BANK,
            category: AccountCategory.ASSET, bankName: "SBI", accountNumber: "AC${ts}", active: true))
        product = productRepository.save(new Product(name: "Cashew ${ts}", unit: "KG", gstRate: 18.0G))
        supplier = newParty("GST Supplier", PartyType.SUPPLIER)
        buyer = newParty("GST Buyer", PartyType.BUYER)
        // Stock to sell: 10 × ₹1,000 bought 10 days ago.
        transactionService.createTransaction(new Transaction(party: supplier, product: product,
            type: TransactionType.PURCHASE, quantity: 10.0G, rate: 1000.0G,
            transactionDate: LocalDateTime.now().minusDays(10)))
    }

    @AfterEach
    void cleanup() {
        TenantContext.clear()
    }

    @Test
    void purchaseGstFollowsProductRateAndReachesTheJournal() {
        assertAmount(1800.0G, balance(system("GST Input")))
        assertAmount(11800.0G, balance(partyLedger(supplier)))   // payable includes GST
    }

    @Test
    void invoicePrintsTheSameGstTheBooksHold() {
        def sale = sell(5.0G, 2000.0G, LocalDateTime.now().minusDays(5))

        assertAmount(1800.0G, sale.gstAmount)
        assertAmount(11800.0G, sale.amount)
        assertAmount(1800.0G, balance(system("GST Output")))
        assertAmount(10000.0G, balance(system("Sales")))
        assertAmount(11800.0G, balance(partyLedger(buyer)))

        def model = new ExtendedModelMap()
        new TransactionTemplate(transactionManager).execute { _ ->
            transactionController.viewInvoice(sale.id, "original", model, new MockHttpServletResponse())
        }
        Map invoice = model.getAttribute("invoice") as Map
        assertEquals("10000.00", invoice.amountFormatted)
        assertEquals("1800.00", invoice.taxAmountFormatted)
        assertEquals("900.00", invoice.cgstAmountFormatted)
        assertEquals("900.00", invoice.sgstAmountFormatted)
        assertEquals("11800.00", invoice.totalAmountFormatted)
    }

    @Test
    void laterPaymentCarriesTheDateTheMoneyMoved() {
        def sale = sell(1.0G, 1000.0G, LocalDateTime.now().minusDays(10))
        LocalDate chequeDate = LocalDate.now().minusDays(3)

        def paid = transactionService.addPaymentToTransaction(sale.id, 500.0G, "BANK_TRANSFER", "CHQ1", "cheque", bank.id, chequeDate)

        def voucher = journalEntryRepository.findAll().find { it.sourceRef?.startsWith("payment:") }
        assertEquals(chequeDate, voucher.entryDate)
        assertEquals(chequeDate, paid.paymentHistory.find { it.referenceNumber == "CHQ1" }.paymentDate)
    }

    @Test
    void paymentDateCannotBeInTheFutureOrBeforeTheInvoice() {
        def sale = sell(1.0G, 1000.0G, LocalDateTime.now().minusDays(2))

        assertThrows(ValidationException) {
            transactionService.addPaymentToTransaction(sale.id, 100.0G, "BANK_TRANSFER", "", "x", bank.id, LocalDate.now().plusDays(1))
        }
        assertThrows(ValidationException) {
            transactionService.addPaymentToTransaction(sale.id, 100.0G, "BANK_TRANSFER", "", "x", bank.id, LocalDate.now().minusDays(5))
        }
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private Transaction sell(BigDecimal qty, BigDecimal rate, LocalDateTime date) {
        return transactionService.createTransaction(new Transaction(party: partyRepository.findById(buyer.id).get(),
            product: product, type: TransactionType.SALE, quantity: qty, rate: rate, transactionDate: date))
    }

    private Party newParty(String name, PartyType type) {
        return partyRepository.findById(partyService.createParty(
            new Party(name: "${name} ${System.nanoTime()}" as String, type: type)).id).get()
    }

    private Account system(String name) {
        accountRepository.findFirstByIsSystemTrueAndAccountHolderName(name)
    }

    private Account partyLedger(Party p) {
        new TransactionTemplate(transactionManager).execute { _ ->
            partyLedgerAccountService.getOrCreateForParty(partyRepository.findById(p.id).get())
        }
    }

    private BigDecimal balance(Account account) {
        ledgerReportService.accountBalance(account, LocalDate.of(1900, 1, 1), LocalDate.now().plusDays(1))
    }

    private static void assertAmount(BigDecimal expected, BigDecimal actual) {
        assertEquals(0, expected.compareTo(actual), "expected ${expected} but was ${actual}")
    }
}
