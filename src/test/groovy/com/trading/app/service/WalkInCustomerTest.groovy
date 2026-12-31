package com.trading.app.service

import com.trading.app.entity.Firm
import com.trading.app.entity.User
import com.trading.app.entity.ledger.Transaction
import com.trading.app.entity.ledger.TransactionCategory
import com.trading.app.entity.ledger.TransactionType
import com.trading.app.entity.party.Party
import com.trading.app.entity.party.PartyType
import com.trading.app.entity.party.PartyCategory
import com.trading.app.exception.ValidationException
import com.trading.app.repository.FirmRepository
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

import java.time.LocalDateTime

import static org.junit.jupiter.api.Assertions.*

@SpringBootTest
class WalkInCustomerTest {

    @Autowired UserRepository userRepository
    @Autowired FirmRepository firmRepository
    @Autowired PartyRepository partyRepository
    @Autowired PartyService partyService
    @Autowired TransactionService transactionService
    @Autowired TransactionRepository transactionRepository
    @Autowired ChartOfAccountsSeeder chartOfAccountsSeeder
    @Autowired EntityManager em
    @Autowired PlatformTransactionManager transactionManager

    Firm firm
    User firmAdmin
    Party walkInParty

    @BeforeEach
    void setup() {
        new TransactionTemplate(transactionManager).execute { _ ->
            ['transaction_reconciliation', 'document', 'payment_history', 'journal_line', 'journal_entry',
             'invoice_line_item', 'transaction', 'expense', 'income', 'inventory', 'cash_payment', 'party']
                .each { em.createNativeQuery("DELETE FROM ${it}" as String).executeUpdate() }
            null
        }
        firm = firmRepository.save(new Firm(name: "Walk-in Firm"))
        firmAdmin = userRepository.save(new User(username: "walkin-firm-${System.nanoTime()}" as String,
            passwordHash: "x", role: "FIRM_ADMIN", firmId: firm.id))
        TenantContext.setUserId(firm.id)
        SecurityContextHolder.context.authentication = new UsernamePasswordAuthenticationToken(
            firmAdmin.username, null, [new SimpleGrantedAuthority("ROLE_FIRM_ADMIN")])
        chartOfAccountsSeeder.ensureSeededForCurrentTenant()

        // Seed walk-in party the same way AdminUserController + V9 do for production firms.
        new TransactionTemplate(transactionManager).execute { _ ->
            em.createNativeQuery(
                'INSERT INTO PARTY (FIRM_ID, NAME, TYPE, CATEGORY, IS_WALK_IN, ' +
                'CURRENT_BALANCE, ADVANCE_RECEIVED, ADVANCE_GIVEN, OPENING_BALANCE, ' +
                'DATE_CREATED, LAST_UPDATED, VERSION) ' +
                'VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12)')
                .setParameter(1, firm.id)
                .setParameter(2, "Walk-in Customer")
                .setParameter(3, PartyType.BUYER.name())
                .setParameter(4, PartyCategory.INDIVIDUAL.name())
                .setParameter(5, true)
                .setParameter(6, 0.0)
                .setParameter(7, 0.0)
                .setParameter(8, 0.0)
                .setParameter(9, 0.0)
                .setParameter(10, new Date())
                .setParameter(11, new Date())
                .setParameter(12, 0L)
                .executeUpdate()
            null
        }
        walkInParty = partyService.getWalkInParty()
    }

    @AfterEach
    void cleanup() {
        SecurityContextHolder.clearContext()
        TenantContext.clear()
        userRepository.deleteById(firmAdmin.id)
        firmRepository.deleteById(firm.id)
    }

    @Test
    void getWalkInPartyReturnsTheSeededInternalParty() {
        assertNotNull(walkInParty)
        assertTrue(walkInParty.isWalkIn)
        assertEquals("Walk-in Customer", walkInParty.name)
    }

    @Test
    void getAllPartiesHidesTheWalkInParty() {
        // Add one regular party; only it should appear in the dropdown list.
        partyService.createParty(new Party(name: "Regular Buyer", type: PartyType.BUYER))

        def visible = partyService.getAllParties()
        assertEquals(1, visible.size())
        assertEquals("Regular Buyer", visible[0].name)
    }

    @Test
    void walkInSaleStoresTypedCustomerNameOnTheTransaction() {
        def sale = transactionService.createTransaction(new Transaction(
            party: walkInParty,
            type: TransactionType.SALE,
            transactionCategory: TransactionCategory.CASH_ONLY,
            quantity: 1.0G, rate: 500.0G,
            transactionDate: LocalDateTime.now(),
            customerName: "Rahul",
            customerPhone: "9876543210"
        ))

        def reloaded = transactionRepository.findById(sale.id).get()
        assertEquals("Rahul", reloaded.customerName)
        assertEquals("9876543210", reloaded.customerPhone)
        assertEquals(walkInParty.id, reloaded.party.id)
    }

    @Test
    void regularPartySaleSnapshotsPartyNameAsCustomerName() {
        def buyer = partyRepository.findById(
            partyService.createParty(new Party(name: "Rahul Traders", type: PartyType.BUYER)).id
        ).get()

        def sale = transactionService.createTransaction(new Transaction(
            party: buyer,
            type: TransactionType.SALE,
            transactionCategory: TransactionCategory.CASH_ONLY,
            quantity: 1.0G, rate: 1000.0G,
            transactionDate: LocalDateTime.now()
            // customerName intentionally blank — the service/entity safety net must snapshot.
        ))

        def reloaded = transactionRepository.findById(sale.id).get()
        assertEquals("Rahul Traders", reloaded.customerName)
    }

    @Test
    void renamingPartyDoesNotRewriteOldInvoiceCustomerName() {
        Long buyerId = partyService.createParty(new Party(name: "Old Name", type: PartyType.BUYER)).id
        def buyer = partyRepository.findById(buyerId).get()
        def sale = transactionService.createTransaction(new Transaction(
            party: buyer,
            type: TransactionType.SALE,
            transactionCategory: TransactionCategory.CASH_ONLY,
            quantity: 1.0G, rate: 100.0G,
            transactionDate: LocalDateTime.now()
        ))

        // Rename after the sale — refetch to avoid stale version from recalculatePartyBalance.
        def fresh = partyRepository.findById(buyerId).get()
        fresh.name = "New Name"
        partyRepository.save(fresh)

        def reloaded = transactionRepository.findById(sale.id).get()
        assertEquals("Old Name", reloaded.customerName,
            "customerName must remain a frozen snapshot after the party is renamed")
    }
}
