package com.trading.app.service

import com.trading.app.controller.StatementExportController
import com.trading.app.entity.Expense
import com.trading.app.entity.ExpenseCategory
import com.trading.app.entity.Product
import com.trading.app.entity.account.Account
import com.trading.app.entity.account.AccountCategory
import com.trading.app.entity.account.AccountType
import com.trading.app.entity.ledger.NoteType
import com.trading.app.entity.ledger.Transaction
import com.trading.app.entity.ledger.TransactionType
import com.trading.app.entity.party.Party
import com.trading.app.entity.party.PartyType
import com.trading.app.repository.AccountRepository
import com.trading.app.repository.PartyRepository
import com.trading.app.repository.ProductRepository
import com.trading.app.security.TenantContext
import com.trading.app.util.CsvEscaper
import com.trading.app.util.LedgerGroup
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

import java.nio.charset.StandardCharsets
import java.time.LocalDate

import static org.junit.jupiter.api.Assertions.assertEquals
import static org.junit.jupiter.api.Assertions.assertThrows
import static org.junit.jupiter.api.Assertions.assertTrue

/** The owner's screens and the accountant's CSV files are two wordings of the same figures. */
@SpringBootTest
class OwnerAndAccountantViewTest {

    @Autowired TransactionService transactionService
    @Autowired PartyService partyService
    @Autowired ExpenseService expenseService
    @Autowired StatementService statementService
    @Autowired LedgerReportService ledgerReportService
    @Autowired InventoryService inventoryService
    @Autowired SearchService searchService
    @Autowired CreditDebitNoteService noteService
    @Autowired StatementExportController exportController
    @Autowired ChartOfAccountsSeeder chartOfAccountsSeeder
    @Autowired AccountRepository accountRepository
    @Autowired PartyRepository partyRepository
    @Autowired ProductRepository productRepository
    @Autowired EntityManager em
    @Autowired PlatformTransactionManager transactionManager

    final LocalDate today = LocalDate.now()
    final LocalDate from = today.minusDays(30)
    Product product
    Party buyer
    Transaction sale

    /** Buy 100 @ 40 less 1,000 discount, buy 10 @ 30 from a BOTH party, sell 40 @ 50, receive 1,000, rent 200, drawing 100. */
    @BeforeEach
    void setup() {
        TenantContext.setUserId(1L)
        new TransactionTemplate(transactionManager).execute { _ ->
            ['credit_debit_note', 'transaction_reconciliation', 'document', 'payment_history', 'journal_line', 'journal_entry',
             'invoice_line_item', 'transaction', 'expense', 'inventory', 'cash_payment', 'party', 'product', 'account']
                .each { em.createNativeQuery("DELETE FROM ${it}" as String).executeUpdate() }
            null
        }
        chartOfAccountsSeeder.ensureSeededForCurrentTenant()
        Account bank = accountRepository.save(new Account(accountHolderName: "Main Bank", type: AccountType.BANK,
            category: AccountCategory.ASSET, bankName: "SBI", accountNumber: "AC${System.nanoTime()}", active: true))
        product = productRepository.save(new Product(name: "Sugar", unit: "KG", gstRate: 5.0G))
        buyer = newParty("Ramesh Kirana", PartyType.BUYER)
        trade(newParty("Krishna Mills", PartyType.SUPPLIER), TransactionType.PURCHASE, 100.0G, 40.0G, 1000.0G)
        trade(newParty("Om Trading", PartyType.BOTH), TransactionType.PURCHASE, 10.0G, 30.0G, 0.0G)
        sale = trade(buyer, TransactionType.SALE, 40.0G, 50.0G, 0.0G)
        transactionService.addPaymentToTransaction(sale.id, 1000.0G, "BANK_TRANSFER", "", "", bank.id, today)
        expenseService.createExpense(new Expense(account: bank, category: ExpenseCategory.RENT, amount: 200.0G, description: "Shop rent", expenseDate: today))
        expenseService.createExpense(new Expense(account: bank, category: ExpenseCategory.OWNER_DRAWING, amount: 100.0G, description: "Household", expenseDate: today))
    }

    @AfterEach
    void cleanup() {
        SecurityContextHolder.clearContext()
        TenantContext.clear()
    }

    @Test
    void profitMoneyAndDuesAgreeWithTheBooks() {
        Map pnl = ledgerReportService.getProfitAndLoss(from, today)
        assertAmount(2000.0G, pnl.revenue)
        assertAmount(1200.0G, pnl.directCosts)              // 40 × (4,000 − 1,000) ÷ 100
        assertAmount(200.0G, pnl.operatingExpenseTotal)     // drawing is not an expense
        assertAmount(600.0G, pnl.netProfit)
        assertAmount(3300.0G, pnl.purchases)                // net of discount, as actually bought
        assertAmount(pnl.directCosts, pnl.openingStock + pnl.purchases - pnl.closingStock)
        assertAmount(pnl.closingStock, inventoryService.getProductWiseSummary().totalValue)

        Map money = statementService.getMoneyFlow(from, today)
        assertAmount(1000.0G, money.totalIn)
        assertAmount(300.0G, money.totalOut)
        assertAmount(money.closing, money.opening + money.totalIn - money.totalOut)

        Map statement = statementService.getBalanceSheet(today)
        assertAmount(0.0G, statement.bs.imbalance)
        Map dues = statementService.getDues(statement.bs)
        assertAmount(1100.0G, dues.toReceiveTotal)
        assertAmount(3465.0G, dues.toPayTotal)              // the BOTH party we owe is not netted from what customers owe
        def om = ledgerReportService.getTrialBalance(today).rows.find { it.account.accountHolderName.startsWith("Om Trading") }
        assertEquals(LedgerGroup.SUNDRY_CREDITORS, om.group)
    }

    @Test
    void csvFilesUseTallyGroupsAndNeedTheExportRight() {
        signIn("ROLE_FIRM_VIEWER")
        assertThrows(AccessDeniedException) { exportController.balanceSheet(today) }

        signIn("CAP_EXPORT")
        String balanceSheet = text(exportController.balanceSheet(today))
        ["  Sundry Creditors,,3465.00", "  Sundry Debtors,,1100.00", "  Stock-in-Hand,,2100.00", "Profit & Loss A/c,,,600.00"]
            .each { assertTrue(balanceSheet.contains(it), "${it} missing in:\n${balanceSheet}") }
        assertEquals((balanceSheet =~ /Total Liabilities,,,(\S+)/)[0][1], (balanceSheet =~ /Total Assets,,,(\S+)/)[0][1])
        assertTrue(text(exportController.profitAndLoss(from, today)).contains("Add: Purchase Accounts,,3300.00"))

        assertEquals("'=1+1", CsvEscaper.escape("=1+1"))    // a name must not run as a formula in Excel
        assertEquals("-5.00", CsvEscaper.escape(-5.00G))
    }

    @Test
    void searchFindsPartiesAndProductsAndANoteCanPointToItsInvoice() {
        assertTrue(searchService.search("ramesh").size() >= 2)   // the party and its sale
        assertTrue(searchService.search("sugar").any { it.type == "Product" })

        def note = noteService.createNote(NoteType.CREDIT, sale.id, null, today, 105.0G, "2 kg returned")
        assertEquals(buyer.id, note.party.id)
        assertAmount(0.0G, ledgerReportService.getBalanceSheet(today).imbalance)
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private Transaction trade(Party party, TransactionType type, BigDecimal qty, BigDecimal rate, BigDecimal discount) {
        transactionService.createTransaction(new Transaction(party: partyRepository.findById(party.id).get(), product: product,
            type: type, quantity: qty, rate: rate, discountAmount: discount, transactionDate: today.atStartOfDay()))
    }

    private Party newParty(String name, PartyType type) {
        partyRepository.findById(partyService.createParty(new Party(name: name, type: type)).id).get()
    }

    private static void signIn(String authority) {
        SecurityContextHolder.context.authentication =
            new UsernamePasswordAuthenticationToken("tester", "n/a", [new SimpleGrantedAuthority(authority)])
    }

    private static String text(def response) { new String(response.body as byte[], StandardCharsets.UTF_8) }

    private static void assertAmount(BigDecimal expected, BigDecimal actual) {
        assertEquals(0, expected.compareTo(actual), "expected ${expected} but was ${actual}")
    }
}
