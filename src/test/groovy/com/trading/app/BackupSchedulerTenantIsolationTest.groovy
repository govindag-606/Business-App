package com.trading.app

import com.trading.app.entity.BackupFrequency
import com.trading.app.entity.Firm
import com.trading.app.entity.FirmSettings
import com.trading.app.entity.User
import com.trading.app.entity.party.Party
import com.trading.app.entity.party.PartyType
import com.trading.app.repository.FirmRepository
import com.trading.app.repository.FirmSettingsRepository
import com.trading.app.repository.PartyRepository
import com.trading.app.repository.UserRepository
import com.trading.app.security.TenantContext
import com.trading.app.service.BackupSchedulerService
import com.trading.app.service.DataPortabilityService
import org.mockito.Mockito
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.web.servlet.MockMvc

import java.util.zip.ZipInputStream

import static org.junit.jupiter.api.Assertions.*
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get

/**
 * Open issue #10: a scheduled backup must never carry another firm's rows or app_user.
 * Two firms, each with a marker party; each firm's auto backup must hold only its own marker.
 * The admin schedule (tenant -1) writes one per-firm backup for every firm plus one all-firms backup.
 */
@SpringBootTest
@AutoConfigureMockMvc(addFilters = false)
class BackupSchedulerTenantIsolationTest {

    @Autowired BackupSchedulerService backupSchedulerService
    @Autowired FirmSettingsRepository firmSettingsRepository
    @Autowired PartyRepository partyRepository
    @Autowired UserRepository userRepository
    @Autowired FirmRepository firmRepository
    @Autowired MockMvc mockMvc

    File tmpDir = File.createTempDir("trading-sched-iso-")
    List<FirmSettings> created = []

    @AfterEach
    void cleanup() {
        // Switch every schedule this test enabled back off, so later runIfDue calls in the shared context stay quiet.
        created.each { s ->
            TenantContext.setUserId(s.firmId)
            def row = firmSettingsRepository.findById(s.id).orElse(null)
            if (row) { row.backupFrequency = BackupFrequency.NONE; firmSettingsRepository.saveAndFlush(row) }
        }
        TenantContext.clear()
        tmpDir.deleteDir()
    }

    @Test
    void firmScheduleBacksUpOnlyThatFirm() {
        def a = firm("iso-a"), b = firm("iso-b")
        String markerA = seed(a), markerB = seed(b)
        schedule(a.id); schedule(b.id)

        backupSchedulerService.runIfDue()

        String zipA = onlyBackupText(new File(tmpDir, "firm-${a.id}"))
        String zipB = onlyBackupText(new File(tmpDir, "firm-${b.id}"))
        assertTrue(zipA.contains(markerA), "firm A backup must hold firm A data")
        assertFalse(zipA.contains(markerB), "firm A backup must NOT hold firm B data")
        // AC-2 (2026-12-31): APP_USER.csv is now included in every firm backup.
        // Firm A's bundle must not leak firm B's username — the tenant filter is firm_id.
        assertFalse(zipA.contains(adminUsername(b)), "firm A backup must NOT hold firm B's username")
        assertTrue(zipB.contains(markerB), "firm B backup must hold firm B data")
        assertFalse(zipB.contains(markerA), "firm B backup must NOT hold firm A data")
    }

    @Test
    void adminScheduleWritesPerFirmAndAllFirmsBackups() {
        def a = firm("iso-c"), b = firm("iso-d")
        String markerA = seed(a), markerB = seed(b)
        schedule(-1L)

        backupSchedulerService.runIfDue()

        String all = onlyBackupText(new File(tmpDir, "all-firms"))
        assertTrue(all.contains(markerA) && all.contains(markerB), "all-firms backup must hold every firm")
        String zipA = onlyBackupText(new File(tmpDir, "firm-${a.id}"))
        assertTrue(zipA.contains(markerA) && !zipA.contains(markerB), "admin per-firm backup must hold only that firm")
        String zipB = onlyBackupText(new File(tmpDir, "firm-${b.id}"))
        assertTrue(zipB.contains(markerB) && !zipB.contains(markerA), "admin per-firm backup must hold only that firm")

        List<Map> listed = backupSchedulerService.listAutoBackups()
        ["all-firms", "firm-${a.id}", "firm-${b.id}"].each { folder ->
            def entry = listed.find { it.folder == folder }
            assertNotNull(entry, "admin list must show a backup in ${folder}")
            assertNotNull(backupSchedulerService.resolveAutoBackup(entry.name as String, folder as String),
                "admin must be able to download the backup in ${folder}")
        }

        String page = mockMvc.perform(get("/admin/data")).andReturn().response.contentAsString
        def entryA = listed.find { it.folder == "firm-${a.id}" }
        assertTrue(page.contains("/admin/backup-file?name=${entryA.name}&amp;folder=firm-${a.id}"),
            "/admin/data must link the per-firm backup for download")
        assertTrue(page.contains("folder=all-firms"), "/admin/data must link the all-firms backup for download")
    }

    @Test
    void oneFirmFailingDoesNotBlockOthersOrLeaveAdminScheduleDue() {
        def bad = firm("iso-e"), good = firm("iso-f")   // usernames sort bad first, so the loop must go on past it
        schedule(-1L)
        def exporter = Mockito.mock(DataPortabilityService)
        // The scheduler now streams each export to a temp file and moves it into place, so stub the File-returning
        // variants; a fresh temp file per call (the move consumes it).
        Closure<File> tmpZip = { String content -> File f = File.createTempFile("iso-", ".zip"); f.text = content; f }
        Mockito.when(exporter.exportCsvBundleFile(Mockito.anyList())).thenAnswer { tmpZip("ALL") }
        Mockito.when(exporter.exportFirmCsvBundleFile(Mockito.anyLong(), Mockito.anyList())).thenAnswer { inv -> tmpZip("FIRM-${inv.arguments[0]}") }
        Mockito.when(exporter.exportFirmCsvBundleFile(Mockito.eq(bad.id), Mockito.anyList())).thenThrow(new IllegalStateException("simulated export failure"))
        def scheduler = new BackupSchedulerService(firmSettingsRepository, exporter, userRepository, firmRepository)

        scheduler.runIfDue()

        assertEquals("ALL", new File(tmpDir, "all-firms").listFiles()[0].text)
        assertEquals("FIRM-${good.id}" as String, new File(tmpDir, "firm-${good.id}").listFiles()[0].text,
            "a firm after the failing one must still be backed up")
        assertFalse(new File(tmpDir, "firm-${bad.id}").exists(), "the failing firm writes nothing")
        assertNotNull(firmSettingsRepository.findById(created[0].id).get().lastAutoBackupAt,
            "the admin schedule must be marked done, or the hourly rerun prunes older all-firms backups")
    }

    @Test
    void resolveRejectsFoldersOutsideTheBackupTree() {
        ["..", "firm-1/..", "firm-x", "other", "firm-1/../all-firms"].each { folder ->
            assertNull(backupSchedulerService.resolveAutoBackup("auto-backup-20200101-000000.zip", folder),
                "folder '${folder}' must be rejected")
        }
    }

    // Returns a Firm; also persists a FIRM_ADMIN user attached to it so tests that want a username
    // (to check backup leakage) can look it up via `adminUsername(firm)`.
    private Firm firm(String prefix) {
        def f = firmRepository.save(new Firm(name: prefix))
        userRepository.save(new User(username: "${prefix}-${System.nanoTime()}" as String,
            passwordHash: "x", role: "FIRM_ADMIN", firmId: f.id))
        return f
    }

    private String adminUsername(Firm f) {
        return userRepository.findByFirmIdOrderByUsernameAsc(f.id).first().username
    }

    private String seed(Firm f) {
        String marker = "ISO-MARKER-${f.name}-${System.nanoTime()}"
        TenantContext.setUserId(f.id)
        partyRepository.saveAndFlush(new Party(name: marker, type: PartyType.BUYER))
        TenantContext.clear()
        return marker
    }

    private void schedule(Long tenant) {
        TenantContext.setUserId(tenant)
        def s = firmSettingsRepository.findFirst().orElse(new FirmSettings())
        s.backupFrequency = BackupFrequency.DAILY
        s.backupDirectory = tmpDir.absolutePath
        s.backupRetentionCount = 0
        s.lastAutoBackupAt = null
        created << firmSettingsRepository.saveAndFlush(s)
        TenantContext.clear()
    }

    /** Reads the single auto-backup zip in dir and returns all its entry names and contents as one string. */
    private static String onlyBackupText(File dir) {
        File[] zips = dir.listFiles({ f -> f.name.startsWith("auto-backup-") } as FileFilter)
        assertNotNull(zips, "no backup folder ${dir.name}")
        assertEquals(1, zips.length, "expected one backup in ${dir.name}")
        StringBuilder sb = new StringBuilder()
        new ZipInputStream(new ByteArrayInputStream(zips[0].bytes)).withCloseable { zin ->
            def e
            while ((e = zin.nextEntry) != null) { sb << e.name << "\n" << new String(zin.readAllBytes(), "UTF-8") << "\n" }
        }
        return sb.toString()
    }
}
