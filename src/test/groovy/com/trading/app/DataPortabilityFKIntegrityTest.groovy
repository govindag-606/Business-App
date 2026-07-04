package com.trading.app

import com.trading.app.entity.*
import com.trading.app.entity.account.*
import com.trading.app.entity.party.*
import com.trading.app.entity.ledger.*
import com.trading.app.repository.*
import com.trading.app.service.DataPortabilityService
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest

import java.time.LocalDate

import static org.junit.jupiter.api.Assertions.*

/**
 * Strengthens DataPortability correctness:
 *   1. Backup file structurally contains schema + sequences + data + FK constraints
 *   2. A Party→CashPayment FK chain survives an export → wipe → restore round-trip
 *      with referential integrity intact
 */
@SpringBootTest
class DataPortabilityFKIntegrityTest {

    @Autowired DataPortabilityService dataPortabilityService
    @Autowired PartyRepository partyRepository
    @Autowired CashPaymentRepository cashPaymentRepository

    @Test
    void backupContainsSchemaSequencesAndData() {
        Party seed = new Party(name: "SCHEMA-CHECK-" + System.currentTimeMillis(), type: PartyType.BUYER)
        partyRepository.saveAndFlush(seed)

        String sql = new String(dataPortabilityService.exportSql(), "UTF-8")

        // H2 2.x emits "CREATE CACHED TABLE" (file mode) or "CREATE MEMORY TABLE" (in-mem)
        assertTrue(sql ==~ /(?s).*CREATE (CACHED |MEMORY )?TABLE.*/,
                   "Backup must contain table-creation statements")
        assertTrue(sql.contains("FOREIGN KEY"),       "Backup must contain FK constraint definitions")
        assertTrue(sql.contains("PRIMARY KEY"),       "Backup must contain PK constraint definitions")
        assertTrue(sql.contains("INSERT INTO"),       "Backup must contain INSERTs")
        assertTrue(sql.contains(seed.name),           "Backup must contain seeded data")
        // Identity-column state is embedded in column DDL (RESTART WITH N) — preserves auto-increment
        assertTrue(sql.contains("RESTART WITH"),      "Backup must preserve identity-column state")
    }

    @Test
    void fkChainSurvivesRoundTrip() {
        String marker = "FK-CHAIN-" + System.currentTimeMillis()
        Party party = partyRepository.saveAndFlush(new Party(name: marker, type: PartyType.BUYER))
        CashPayment p1 = cashPaymentRepository.saveAndFlush(new CashPayment(
            party: party, type: PaymentType.RECEIVED, amount: 1000.0G,
            paymentMode: PaymentMode.CASH, paymentDate: LocalDate.now(),
            description: "Test 1"
        ))
        CashPayment p2 = cashPaymentRepository.saveAndFlush(new CashPayment(
            party: party, type: PaymentType.RECEIVED, amount: 2500.0G,
            paymentMode: PaymentMode.CASH, paymentDate: LocalDate.now(),
            description: "Test 2"
        ))

        byte[] snapshot = dataPortabilityService.exportSql()

        // Destructive change: delete the parent. With FK CASCADE this would orphan; with FK RESTRICT
        // it errors. Either way, we wipe state before restore so the round-trip is genuine.
        cashPaymentRepository.delete(p1)
        cashPaymentRepository.delete(p2)
        partyRepository.delete(party)
        partyRepository.flush()
        assertFalse(partyRepository.findAll().any { it.name == marker }, "Party gone pre-restore")

        dataPortabilityService.importSql(snapshot)

        def restoredParty = partyRepository.findAll().find { it.name == marker }
        assertNotNull(restoredParty, "Party restored")
        Long restoredPartyId = restoredParty.id
        def restoredPayments = cashPaymentRepository.findByPartyId(restoredPartyId)
        assertEquals(2, restoredPayments.size(), "Both child CashPayments restored under the parent")
        assertEquals(3500.0G, (restoredPayments.sum { it.amount } ?: 0.0G).setScale(1),
                     "Restored payment amounts intact")
        // FK integrity check via repository query (no lazy traversal across session)
        assertEquals(2, cashPaymentRepository.findByPartyId(restoredPartyId).size(),
                     "FK CashPayment.party_id → Party.id intact after restore")

        // Proves NO restart needed: identity sequence + version column work for fresh writes
        // through the same Spring context that just ran the restore.
        Party fresh = partyRepository.saveAndFlush(
            new Party(name: "POST-RESTORE-" + System.currentTimeMillis(), type: PartyType.SUPPLIER))
        assertNotNull(fresh.id, "Identity sequence works after restore (no restart needed)")
        fresh.contactPerson = "updated"
        partyRepository.saveAndFlush(fresh)  // @Version increment path — exercises optimistic locking
    }
}
