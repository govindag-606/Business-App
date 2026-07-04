package com.trading.app

import com.trading.app.entity.party.Party
import com.trading.app.entity.party.PartyType
import com.trading.app.repository.PartyRepository
import com.trading.app.service.DataPortabilityService
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest

import java.util.zip.ZipInputStream

import static org.junit.jupiter.api.Assertions.*

@SpringBootTest
class CsvBundleExportTest {

    @Autowired DataPortabilityService dataPortabilityService
    @Autowired PartyRepository partyRepository

    @Test
    void csvBundleContainsManifestAndPerTableCsv() {
        String marker = "CSV-EXPORT-" + System.currentTimeMillis()
        partyRepository.saveAndFlush(new Party(name: marker, type: PartyType.BUYER))

        byte[] zip = dataPortabilityService.exportCsvBundle()
        assertTrue(zip.length > 0, "ZIP must be non-empty")

        Map<String, String> entries = [:]
        new ZipInputStream(new ByteArrayInputStream(zip)).withCloseable { z ->
            def e
            byte[] buf = new byte[8192]
            while ((e = z.nextEntry) != null) {
                ByteArrayOutputStream out = new ByteArrayOutputStream()
                int n
                while ((n = z.read(buf)) > 0) out.write(buf, 0, n)
                entries[e.name] = new String(out.toByteArray(), "UTF-8")
                z.closeEntry()
            }
        }

        // Manifest must list the tables
        assertTrue(entries.containsKey("manifest.json"), "manifest.json must be in the bundle")
        assertTrue(entries["manifest.json"].contains('"tables"'), "manifest lists tables")
        assertTrue(entries["manifest.json"].contains('"format": "csv-per-table-v1"'), "manifest has format tag")

        // Expect a Party CSV containing the marker row
        def partyCsv = entries.keySet().find { it.equalsIgnoreCase("PARTY.csv") }
        assertNotNull(partyCsv, "Bundle should include PARTY.csv")
        assertTrue(entries[partyCsv].contains(marker), "PARTY.csv should contain the seeded marker row")

        // At least the core entities have CSVs
        ["PARTY.csv", "ACCOUNT.csv", "FIRM_SETTINGS.csv"].each { needle ->
            assertNotNull(entries.keySet().find { it.equalsIgnoreCase(needle) },
                         "Bundle should include ${needle}")
        }
    }
}
