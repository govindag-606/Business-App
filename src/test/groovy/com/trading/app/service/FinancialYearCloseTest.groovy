package com.trading.app.service

import com.trading.app.entity.User
import com.trading.app.entity.ledger.Transaction
import com.trading.app.entity.ledger.TransactionCategory
import com.trading.app.entity.ledger.TransactionType
import com.trading.app.entity.party.Party
import com.trading.app.entity.party.PartyType
import com.trading.app.repository.JournalEntryRepository
import com.trading.app.repository.PartyRepository
import com.trading.app.repository.TransactionRepository
import com.trading.app.repository.UserRepository
import com.trading.app.security.TenantContext
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime

import static org.junit.jupiter.api.Assertions.*

/** Closing a financial year end to end, as the Settings page "Close Year" button does. */
@SpringBootTest
class FinancialYearCloseTest {

    static final String PAST_FY = "2024-25"   // default FY start 1 April → 1 Apr 2024 – 31 Mar 2025

    @Autowired FinancialYearService financialYearService
    @Autowired TransactionService transactionService
    @Autowired PartyService partyService
    @Autowired ChartOfAccountsSeeder chartOfAccountsSeeder
    @Autowired UserRepository userRepository
    @Autowired PartyRepository partyRepository
    @Autowired TransactionRepository transactionRepository
    @Autowired JournalEntryRepository journalEntryRepository
    @Autowired EntityManager em
    @Autowired PlatformTransactionManager transactionManager

    User firm
    Party buyer
    Transaction sale

    @BeforeEach
    void setup() {
        new TransactionTemplate(transactionManager).execute { _ ->
            ['transaction_reconciliation', 'document', 'payment_history', 'journal_line', 'journal_entry',
             'invoice_line_item', 'transaction', 'expense', 'income', 'inventory', 'cash_payment', 'party']
                .each { em.createNativeQuery("DELETE FROM ${it}" as String).executeUpdate() }
            null
        }
        financialYearService.clearClosedYearsCache()
        firm = userRepository.save(new User(username: "fy-firm-${System.nanoTime()}" as String,
            passwordHash: "x", role: "FIRM", firmName: "FY Firm"))
        TenantContext.setUserId(firm.id)
        SecurityContextHolder.context.authentication = new UsernamePasswordAuthenticationToken(
            firm.username, null, [new SimpleGrantedAuthority("ROLE_FIRM")])
        chartOfAccountsSeeder.ensureSeededForCurrentTenant()

        buyer = partyRepository.findById(partyService.createParty(
            new Party(name: "FY Buyer ${System.nanoTime()}" as String, type: PartyType.BUYER)).id).get()
        sale = transactionService.createTransaction(new Transaction(party: buyer, type: TransactionType.SALE,
            transactionCategory: TransactionCategory.CASH_ONLY, quantity: 10.0G, rate: 100.0G,
            transactionDate: LocalDateTime.of(2024, 6, 10, 10, 0)))
    }

    @AfterEach
    void cleanup() {
        SecurityContextHolder.clearContext()
        TenantContext.clear()
        financialYearService.clearClosedYearsCache()
        userRepository.deleteById(firm.id)
    }

    @Test
    void closingLocksRowsPostsClosingJournalAndRefreshesClosedYears() {
        assertEquals(PAST_FY, sale.financialYear)
        assertTrue(financialYearService.getClosableFinancialYears().contains(PAST_FY))
        assertFalse(financialYearService.getClosedFinancialYears().contains(PAST_FY))   // fills the cache

        financialYearService.closeFinancialYear(PAST_FY)

        assertNotNull(transactionRepository.findById(sale.id).get().closedAt)
        assertFalse(journalEntryRepository.findBySourceRef("fyClose:${PAST_FY}" as String).isEmpty())
        assertTrue(financialYearService.getClosedFinancialYears().contains(PAST_FY), "cache must be evicted on close")
        assertFalse(financialYearService.getClosableFinancialYears().contains(PAST_FY))
    }

    @Test
    void closedYearsAreCachedPerFirm() {
        financialYearService.closeFinancialYear(PAST_FY)
        assertTrue(financialYearService.getClosedFinancialYears().contains(PAST_FY))

        TenantContext.setUserId(firm.id + 100000)   // another firm with no closed year
        assertFalse(financialYearService.getClosedFinancialYears().contains(PAST_FY))
    }

    @Test
    void currentYearCannotBeClosed() {
        String current = financialYearService.calculateFinancialYear(LocalDate.now())
        assertThrows(IllegalArgumentException) { financialYearService.closeFinancialYear(current) }
    }

    @Test
    void mismatchedYearLabelIsRejected() {
        // "2024-26" matches YYYY-YY but is not a real FY; it must not close 2024-25's P&L.
        assertThrows(IllegalArgumentException) { financialYearService.closeFinancialYear("2024-26") }
        assertTrue(journalEntryRepository.findBySourceRef("fyClose:2024-26").isEmpty())
    }

    @Test
    void adjustmentEntryCanBeCreatedForClosedYear() {
        financialYearService.closeFinancialYear(PAST_FY)

        // createAdjustmentEntry always books a PURCHASE, so only a supplier party passes validation
        // (open design point: direction for buyers, and it posts no journal yet).
        def supplier = partyRepository.findById(partyService.createParty(
            new Party(name: "FY Supplier ${System.nanoTime()}" as String, type: PartyType.SUPPLIER)).id).get()
        def adj = financialYearService.createAdjustmentEntry(PAST_FY, "Rate correction", 50.0G, supplier)

        assertEquals(TransactionCategory.CASH_ONLY, adj.transactionCategory)
        assertNotNull(adj.closedAt)
    }
}
