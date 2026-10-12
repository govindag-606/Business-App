package com.trading.app

import com.trading.app.entity.BackupFrequency
import com.trading.app.repository.FirmSettingsRepository
import com.trading.app.service.BackupSchedulerService
import com.trading.app.service.FirmSettingsService
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest

import static org.junit.jupiter.api.Assertions.*

@SpringBootTest
class BackupSchedulerTest {

    @Autowired BackupSchedulerService backupSchedulerService
    @Autowired FirmSettingsRepository firmSettingsRepository
    @Autowired FirmSettingsService    firmSettingsService

    @Test
    void writesBackupWhenDueAndRespectsRetention() {
        File tmpDir = File.createTempDir("trading-sched-")
        try {
            def s = firmSettingsService.getSettings()   // returns a default if DB row absent
            s.backupFrequency      = BackupFrequency.DAILY
            s.backupDirectory      = tmpDir.absolutePath
            s.backupRetentionCount = 2
            s.lastAutoBackupAt     = null   // force-due
            def savedSettings = firmSettingsRepository.saveAndFlush(s)

            // Per-firm backup folder: scheduler writes to {backupDirectory}/firm-{ownerUserId}/
            File firmDir = new File(tmpDir, "firm-${savedSettings.ownerUserId}")
            firmDir.mkdirs()

            // Pre-existing fake old auto-backups in the firm folder — should be pruned to retention=2
            (1..4).each { i ->
                File f = new File(firmDir, "auto-backup-2020010${i}-000000.zip")
                f.text = "PK" + ("placeholder ${i}" * 10)  // ZIP magic bytes + content
                f.setLastModified(1000L * i)   // strictly increasing ages, so age-order is deterministic
            }

            backupSchedulerService.runIfDue()

            def remaining = firmDir.listFiles({ f -> f.name.startsWith("auto-backup-") && f.name.endsWith(".zip") } as FileFilter)
            assertEquals(2, remaining.length,
                "Retention=2: should keep newest 2 of {4 placeholders + 1 new CSV bundle} = drop 3 oldest")
            assertTrue(remaining.any { it.length() > 100 },
                "The new CSV bundle should be present and non-trivial")
            // The new dump (filename starts with today's date) must be in the kept set; placeholders are all 2020-dated
            assertTrue(remaining.any { !it.name.startsWith("auto-backup-2020") },
                "The freshly written backup must be retained")

            def reloaded = firmSettingsRepository.findAll().find { true }
            assertNotNull(reloaded.lastAutoBackupAt, "lastAutoBackupAt should be set after a run")

            // Second invocation with frequency still DAILY should be a no-op (not yet due) — file count stays the same
            Set<String> before = remaining.collect { it.name } as Set
            backupSchedulerService.runIfDue()
            Set<String> after = firmDir.listFiles({ f -> f.name.startsWith("auto-backup-") && f.name.endsWith(".zip") } as FileFilter)
                                       .collect { it.name } as Set
            assertEquals(before, after, "Not-due run should not write a new file")
        } finally {
            // Recursively clean per-firm folder + root
            tmpDir.listFiles()?.each {
                if (it.isDirectory()) it.listFiles()?.each { f -> f.delete() }
                it.delete()
            }
            tmpDir.delete()
        }
    }

    @Test
    void disabledFrequencyDoesNothing() {
        File tmpDir = File.createTempDir("trading-sched-disabled-")
        try {
            def s = firmSettingsService.getSettings()   // returns a default if DB row absent
            s.backupFrequency  = BackupFrequency.NONE
            s.backupDirectory  = tmpDir.absolutePath
            s.lastAutoBackupAt = null
            firmSettingsRepository.saveAndFlush(s)

            backupSchedulerService.runIfDue()

            assertEquals(0, tmpDir.listFiles()?.length ?: 0,
                "NONE frequency must not produce any files")
        } finally {
            tmpDir.listFiles()?.each { it.delete() }
            tmpDir.delete()
        }
    }
}
