package com.trading.app.service
import groovy.transform.PackageScope

import com.trading.app.exception.ValidationException
import com.trading.app.entity.BackupFrequency
import com.trading.app.repository.FirmSettingsRepository
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service

import jakarta.annotation.PostConstruct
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
    private static final String AUTO_BACKUP_SUFFIX = ".zip"  // CSV bundles are universal, not H2-specific SQL
    private static volatile List<Map> cachedBackupList = null
    private static volatile long lastCacheTime = 0
    private static final long CACHE_TTL_MS = 10000  // 10 second cache

    @PackageScope final FirmSettingsRepository firmSettingsRepository
    @PackageScope final DataPortabilityService dataPortabilityService

    BackupSchedulerService(FirmSettingsRepository firmSettingsRepository, DataPortabilityService dataPortabilityService) {
        this.firmSettingsRepository = firmSettingsRepository
        this.dataPortabilityService = dataPortabilityService
    }

    @PostConstruct
    void validateBackupDirectory() {
        try {
            def settings = firmSettingsRepository.findFirst().orElse(null)
            if (!settings) return
            File dir = new File(settings.backupDirectory ?: "./backups")
            if (!dir.exists()) {
                if (!dir.mkdirs()) {
                    log.warn("Failed to create backup directory: {}", dir.absolutePath)
                    return
                }
                log.info("Created backup directory: {}", dir.absolutePath)
            }
            if (!dir.canWrite()) {
                log.warn("Backup directory is not writable: {}", dir.absolutePath)
            } else {
                log.info("Backup directory validated: {}", dir.absolutePath)
            }
        } catch (Exception e) {
            log.warn("Error validating backup directory: {}", e.message)
        }
    }

    @Scheduled(cron = "0 0 * * * *")   // top of every hour
    void runIfDue() {
        // Iterate every firm, independently decide if it's due. Each firm's backup runs
        // under its own tenant context so DataPortabilityService's CSV export sees only
        // that firm's data (and writes to the firm's own folder).
        def allFirms = firmSettingsRepository.findAllAcrossTenants()
        allFirms.each { settings ->
            BackupFrequency freq = settings.backupFrequency ?: BackupFrequency.NONE
            if (freq == BackupFrequency.NONE) return

            long intervalMs = freq.interval.toMillis()
            long lastMs = settings.lastAutoBackupAt?.time ?: 0L
            if ((System.currentTimeMillis() - lastMs) < intervalMs) return  // not due yet

            Long tenantId = settings.ownerUserId
            Long prev = com.trading.app.security.TenantContext.getUserId()
            try {
                com.trading.app.security.TenantContext.setUserId(tenantId)
                doBackup(settings)
            } catch (Exception e) {
                log.error("Scheduled auto-backup for firm {} failed: {}", tenantId, e.message, e)
            } finally {
                if (prev == null) {
                    com.trading.app.security.TenantContext.clear()
                } else {
                    com.trading.app.security.TenantContext.setUserId(prev)
                }
            }
        }
    }

    /** Force a backup right now regardless of schedule. Used by the "Backup Now" admin button
     *  under the currently-authenticated FIRM user's tenant context. */
    File runNow() {
        def settings = firmSettingsRepository.findFirst().orElse(null)
        if (!settings) throw new ValidationException("FirmSettings not initialized — visit /settings first.")
        return doBackup(settings)
    }

    private File doBackup(def settings) {
        // Per-firm folder: `{backupDirectory}/firm-{ownerUserId}/` keeps every tenant's archives
        // isolated so one firm can never overwrite another's.
        File rootDir = new File(settings.backupDirectory ?: "./backups")
        File dir = settings.ownerUserId != null ? new File(rootDir, "firm-${settings.ownerUserId}") : rootDir
        if (!dir.exists()) dir.mkdirs()
        String ts = new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date())
        File out = new File(dir, "${AUTO_BACKUP_PREFIX}${ts}${AUTO_BACKUP_SUFFIX}")
        // Use CSV bundles (universal, portable) not H2-specific SQL dumps
        out.bytes = dataPortabilityService.exportCsvBundle()

        settings.lastAutoBackupAt = new Date()
        firmSettingsRepository.save(settings)
        log.info("Auto-backup written for firm {} (CSV bundle): {}", settings.ownerUserId, out.absolutePath)

        pruneOld(dir, settings.backupRetentionCount ?: 0)
        return out
    }

    /** List existing auto-backup files in the configured directory, newest first. (Cached for 10s) */
    List<Map> listAutoBackups() {
        long now = System.currentTimeMillis()
        if (cachedBackupList != null && (now - lastCacheTime) < CACHE_TTL_MS) {
            return cachedBackupList
        }
        File dir = autoBackupDir()
        List<Map> result = []
        if (dir.exists()) {
            File[] files = dir.listFiles({ f -> f.name.startsWith(AUTO_BACKUP_PREFIX) && f.name.endsWith(AUTO_BACKUP_SUFFIX) } as FileFilter)
            if (files) {
                result = (files as List).sort(false) { a, b -> b.name <=> a.name }
                                        .collect { f -> [name: f.name, sizeBytes: f.length(), modified: new Date(f.lastModified())] }
            }
        }
        cachedBackupList = result
        lastCacheTime = now
        return result
    }

    /** Invalidate the auto-backup list cache. Called when backups are created/deleted. */
    void invalidateBackupCache() {
        cachedBackupList = null
    }

    /** Resolve a filename to a File inside the auto-backup dir, rejecting path traversal.
     *  Returns null if the name doesn't match the auto-backup naming convention. */
    File resolveAutoBackup(String filename) {
        if (!filename) return null
        if (!filename.startsWith(AUTO_BACKUP_PREFIX) || !filename.endsWith(AUTO_BACKUP_SUFFIX)) return null
        if (filename.contains("/") || filename.contains("\\") || filename.contains("..")) return null
        File dir = autoBackupDir()
        File f = new File(dir, filename)
        // canonical check: the resolved file must actually live inside dir
        if (f.canonicalFile.parentFile != dir.canonicalFile) return null
        return f.exists() ? f : null
    }

    private File autoBackupDir() {
        def settings = firmSettingsRepository.findFirst().orElse(null)
        return new File(settings?.backupDirectory ?: "./backups")
    }

    private void pruneOld(File dir, int keep) {
        if (keep <= 0) return
        File[] files = dir.listFiles({ f -> f.name.startsWith(AUTO_BACKUP_PREFIX) && f.name.endsWith(AUTO_BACKUP_SUFFIX) } as FileFilter)
        if (files == null || files.length <= keep) return
        // Sort by filename desc — names embed yyyyMMdd-HHmmss so lex-desc = newest first.
        // ponytail: filesystem lastModified can round/lose precision; filename ordering is deterministic.
        List<File> sorted = (files as List).sort(false) { a, b -> b.name <=> a.name }
        sorted.drop(keep).each { f -> f.delete() }
        cachedBackupList = null  // invalidate cache
    }
}
