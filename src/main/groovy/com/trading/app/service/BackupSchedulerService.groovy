package com.trading.app.service

import com.trading.app.entity.BackupFrequency
import com.trading.app.repository.FirmSettingsRepository
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service

import java.text.SimpleDateFormat

/**
 * Runs every hour. If the configured backup frequency is due, writes a snapshot to disk
 * and prunes old auto-backups beyond the retention count.
 *
 * ponytail: hourly tick is good enough for daily/weekly/monthly cadence — sub-hour precision
 * is not what backup users care about. Upgrade to a per-frequency cron only if SLOs demand it.
 */
@Service
class BackupSchedulerService {

    private static final Logger log = LoggerFactory.getLogger(BackupSchedulerService.class)
    private static final String AUTO_BACKUP_PREFIX = "auto-backup-"

    @Autowired FirmSettingsRepository firmSettingsRepository
    @Autowired DataPortabilityService dataPortabilityService

    @Scheduled(cron = "0 0 * * * *")   // top of every hour
    void runIfDue() {
        def settings = firmSettingsRepository.findAll().find { true }
        if (!settings) return
        BackupFrequency freq = settings.backupFrequency ?: BackupFrequency.NONE
        if (freq == BackupFrequency.NONE) return

        long intervalMs = freq.interval.toMillis()
        long lastMs = settings.lastAutoBackupAt?.time ?: 0L
        if ((System.currentTimeMillis() - lastMs) < intervalMs) return  // not due yet

        try {
            File dir = new File(settings.backupDirectory ?: "./backups")
            if (!dir.exists()) dir.mkdirs()
            String ts = new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date())
            File out = new File(dir, "${AUTO_BACKUP_PREFIX}${ts}.sql")
            out.bytes = dataPortabilityService.exportSql()

            settings.lastAutoBackupAt = new Date()
            firmSettingsRepository.save(settings)
            log.info("Auto-backup written: {}", out.absolutePath)

            pruneOld(dir, settings.backupRetentionCount ?: 0)
        } catch (Exception e) {
            log.error("Auto-backup failed: {}", e.message, e)
        }
    }

    private void pruneOld(File dir, int keep) {
        if (keep <= 0) return
        File[] files = dir.listFiles({ f -> f.name.startsWith(AUTO_BACKUP_PREFIX) && f.name.endsWith(".sql") } as FileFilter)
        if (files == null || files.length <= keep) return
        // Sort by filename desc — names embed yyyyMMdd-HHmmss so lex-desc = newest first.
        // ponytail: filesystem lastModified can round/lose precision; filename ordering is deterministic.
        List<File> sorted = (files as List).sort(false) { a, b -> b.name <=> a.name }
        sorted.drop(keep).each { f -> f.delete() }
    }
}
