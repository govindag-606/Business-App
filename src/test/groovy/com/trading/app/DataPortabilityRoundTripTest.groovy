package com.trading.app

import com.trading.app.entity.party.Party
import com.trading.app.entity.party.PartyType
import com.trading.app.repository.PartyRepository
import com.trading.app.service.DataPortabilityService
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest

import static org.junit.jupiter.api.Assertions.*

/**
 * Smoke test: insert a party, export, mutate state, restore — verify original state is back.
 * Single test covers the export+restore happy path end to end.
 */
@SpringBootTest
class DataPortabilityRoundTripTest {

    @Autowired DataPortabilityService dataPortabilityService
    @Autowired PartyRepository partyRepository

    @Test
    void exportAndRestoreRoundTripsPartyData() {
        // Seed a distinctive party so we can tell the snapshot apart from any post-snapshot state.
        String marker = "ROUNDTRIP-" + System.currentTimeMillis()
        Party p = new Party(name: marker, type: PartyType.BUYER)
        Party saved = partyRepository.saveAndFlush(p)
        Long seededId = saved.id
        assertNotNull(seededId, "Saved party should have an id")

        // Snapshot the DB with the marker present.
        byte[] snapshot = dataPortabilityService.exportSql()
        assertTrue(snapshot.length > 0, "Snapshot should be non-empty")
        String sqlText = new String(snapshot, "UTF-8")
        assertTrue(sqlText.contains(marker), "Snapshot should contain the seeded party name")

        // Mutate state: delete the marker party. After restore, it should reappear.
        partyRepository.deleteById(seededId)
        partyRepository.flush()
        assertFalse(partyRepository.findAll().any { it.name == marker }, "Marker should be gone before restore")

        // Restore from snapshot.
        dataPortabilityService.importSql(snapshot)

        // After restore, the marker party should be back (possibly under a new ID).
        def restored = partyRepository.findAll().find { it.name == marker }
        assertNotNull(restored, "Marker party should reappear after restore")
        assertEquals(PartyType.BUYER, restored.type)
    }
}
