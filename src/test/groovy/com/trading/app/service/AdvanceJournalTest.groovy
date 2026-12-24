package com.trading.app.service

import com.trading.app.entity.account.Account
import com.trading.app.entity.account.AccountCategory
import com.trading.app.entity.account.AccountType
import com.trading.app.entity.ledger.CashPayment
import com.trading.app.entity.ledger.PaymentType
import com.trading.app.entity.ledger.PaymentMode
import com.trading.app.entity.ledger.Transaction
import com.trading.app.entity.ledger.TransactionCategory
import com.trading.app.entity.ledger.TransactionType
import com.trading.app.entity.party.Party
import com.trading.app.entity.party.PartyType
import com.trading.app.repository.AccountRepository
import com.trading.app.repository.PartyRepository
import com.trading.app.security.TenantContext
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

import java.time.LocalDate

import static org.junit.jupiter.api.Assertions.assertEquals

/**
 * Party-level cash payments (cash form, opening balance, reconciliation adjustment) are
 * advances in the business model (advanceReceived / advanceGiven). Their journal must
 * sit in Customer Advances / Supplier Advances, the same accounts AdvanceService draws
 * from when an advance is applied to an invoice.
 */
@SpringBootTest
class AdvanceJournalTest {

    @Autowired PartyService partyService
    @Autowired CashPaymentService cashPaymentService
    @Autowired TransactionService transactionService
    @Autowired LedgerReportService ledgerReportService
    @Autowired PartyLedgerAccountService partyLedgerAccountService
    @Autowired ChartOfAccountsSeeder chartOfAccountsSeeder
    @Autowired AccountRepository accountRepository
    @Autowired PartyRepository partyRepository
    @Autowired EntityManager em
    @Autowired PlatformTransactionManager transactionManager

    Account bank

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
        long ts = System.currentTimeMillis()
        bank = accountRepository.save(new Account(accountHolderName: "Bank ${ts}", type: AccountType.BANK, category: AccountCategory.ASSET,
            bankName: "SBI", accountNumber: "AC${ts}", active: true))
    }

    @AfterEach
    void cleanup() {
        TenantContext.clear()
    }

    @Test
    void openingReceivedIsCustomerAdvanceNotReceivable() {
        def buyer = newParty("Opening Buyer", PartyType.BUYER, 5000.0G)   // + = they paid us advance

        assertBalance(5000.0G, system("Customer Advances"))
        assertBalance(0.0G, partyLedger(buyer))
        assertEquals(0, 5000.0G.compareTo(partyRepository.findById(buyer.id).get().advanceReceived))
        assertBalanced()
    }

    @Test
    void openingPaidIsSupplierAdvanceAgainstCapital() {
        def supplier = newParty("Opening Supplier", PartyType.SUPPLIER, -3000.0G)   // − = we paid them advance

        assertBalance(3000.0G, system("Supplier Advances"))
        assertBalance(3000.0G, system("Capital A/c"))
        assertBalance(0.0G, partyLedger(supplier))
        assertBalanced()
    }

    @Test
    void cashFormAdvanceReceivedThenAppliedToSaleClearsCustomerAdvances() {
        def buyer = newParty("Cash Buyer", PartyType.BUYER)
        cashForm(buyer, PaymentType.RECEIVED, 3000.0G)

        assertBalance(3000.0G, system("Customer Advances"))
        assertBalance(0.0G, partyLedger(buyer))

        transactionService.createTransaction(new Transaction(party: party(buyer),
            type: TransactionType.SALE, transactionCategory: TransactionCategory.CASH_ONLY,
            quantity: 30.0G, rate: 100.0G), 3000.0G)

        assertBalance(0.0G, system("Customer Advances"))
        assertBalance(0.0G, partyLedger(buyer))
        assertBalanced()
    }

    @Test
    void cashFormAdvancePaidThenAppliedToPurchaseClearsSupplierAdvances() {
        def supplier = newParty("Cash Supplier", PartyType.SUPPLIER)
        cashForm(supplier, PaymentType.PAID, 2000.0G)

        assertBalance(2000.0G, system("Supplier Advances"))
        assertBalance(0.0G, partyLedger(supplier))

        transactionService.createTransaction(new Transaction(party: party(supplier),
            type: TransactionType.PURCHASE, transactionCategory: TransactionCategory.CASH_ONLY,
            quantity: 20.0G, rate: 100.0G), 2000.0G)

        assertBalance(0.0G, system("Supplier Advances"))
        assertBalance(0.0G, partyLedger(supplier))
        assertBalanced()
    }

    @Test
    void paidBackAgainstReceivedAdvanceIsRefundFromCustomerAdvances() {
        def buyer = newParty("Refund Buyer", PartyType.BUYER)
        cashForm(buyer, PaymentType.RECEIVED, 1000.0G)
        cashForm(buyer, PaymentType.PAID, 400.0G)

        assertBalance(600.0G, system("Customer Advances"))
        assertBalance(0.0G, system("Supplier Advances"))
        assertBalanced()
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private Party newParty(String name, PartyType type, BigDecimal opening = 0.0G) {
        def dto = partyService.createParty(new Party(name: "${name} ${System.nanoTime()}" as String, type: type,
            openingBalance: opening))   // maxTransactionAmount null = no cap
        return partyRepository.findById(dto.id).get()
    }

    private Party party(Party p) { partyRepository.findById(p.id).get() }

    private void cashForm(Party p, PaymentType type, BigDecimal amount) {
        def fresh = party(p)
        cashPaymentService.createCashPaymentWithAdvanceUpdate(new CashPayment(party: fresh, type: type,
            paymentMode: PaymentMode.BANK_TRANSFER, amount: amount, account: bank,
            paymentDate: LocalDate.now(), description: "Cash form ${type}"), fresh)
    }

    private Account system(String name) {
        accountRepository.findAll().find { it.isSystem && it.accountHolderName == name }
    }

    private Account partyLedger(Party p) {
        new TransactionTemplate(transactionManager).execute { _ -> partyLedgerAccountService.getOrCreateForParty(party(p)) }
    }

    private void assertBalance(BigDecimal expected, Account account) {
        BigDecimal actual = ledgerReportService.accountBalance(account, LocalDate.of(1900, 1, 1), LocalDate.now().plusDays(1))
        assertEquals(0, expected.compareTo(actual), "${account.accountHolderName}: expected ${expected} but was ${actual}")
    }

    private void assertBalanced() {
        def bs = ledgerReportService.getTrialBalance(LocalDate.now().plusDays(1))
        assertEquals(0, (bs.drTotal as BigDecimal).compareTo(bs.crTotal as BigDecimal), "trial balance must balance: ${bs}")
    }
}
