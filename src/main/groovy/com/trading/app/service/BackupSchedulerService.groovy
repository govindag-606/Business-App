package com.trading.app.service
import groovy.transform.PackageScope

import com.trading.app.exception.ValidationException
import com.trading.app.entity.BackupFrequency
import com.trading.app.repository.FirmRepository
import com.trading.app.repository.FirmSettingsRepository
import com.trading.app.repository.UserRepository
import com.trading.app.security.CurrentTenantResolver
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service

import jakarta.annotation.PostConstruct
import java.nio.file.Files
import java.nio.file.StandardCopyOption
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
    private static final String ALL_FIRMS_FOLDER = "all-firms"
    private static final String FOLDER_PATTERN = /^(all-firms|firm-\d+)$/

    @PackageScope final FirmSettingsRepository firmSettingsRepository
    @PackageScope final DataPortabilityService dataPortabilityService
    @PackageScope final UserRepository userRepository
    @PackageScope final FirmRepository firmRepository

    BackupSchedulerService(FirmSettingsRepository firmSettingsRepository, DataPortabilityService dataPortabilityService,
                           UserRepository userRepository, FirmRepository firmRepository) {
        this.firmSettingsRepository = firmSettingsRepository
        this.dataPortabilityService = dataPortabilityService
        this.userRepository = userRepository
        this.firmRepository = firmRepository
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
        // Iterate every schedule (each firm's, plus the admin's under tenant -1) and decide independently if it's due.
        def allFirms = firmSettingsRepository.findAllAcrossTenants()
        allFirms.each { settings ->
            BackupFrequency freq = settings.backupFrequency ?: BackupFrequency.NONE
            if (freq == BackupFrequency.NONE) return

            long intervalMs = freq.interval.toMillis()
            long lastMs = settings.lastAutoBackupAt?.time ?: 0L
            if ((System.currentTimeMillis() - lastMs) < intervalMs) return  // not due yet

            Long tenantId = settings.firmId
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

    /** Force a backup right now regardless of schedule, for the current tenant's schedule
     *  (from /admin/backup-now this is the admin's: every firm plus all-firms).
     *  @param leftOut gets the documents whose file could not be read */
    File runNow(List<Long> leftOut = []) {
        def settings = firmSettingsRepository.findFirst().orElse(null)
        if (!settings) throw new ValidationException("Save the backup schedule first.")
        return doBackup(settings, leftOut)
    }

    private File doBackup(def settings, List<Long> leftOut = []) {
        // Exports read over raw JDBC, which ignores @TenantId: a firm backup must use the owner-filtered
        // export, and only the admin schedule (tenant -1) may write the full database.
        File rootDir = new File(settings.backupDirectory ?: "./backups")
        int keep = settings.backupRetentionCount ?: 0
        File out
        if (settings.firmId == CurrentTenantResolver.NO_TENANT_SENTINEL) {
            out = writeBackup(new File(rootDir, ALL_FIRMS_FOLDER), dataPortabilityService.exportCsvBundleFile(leftOut), keep, leftOut)
            // One failing firm must not block the others or leave the schedule due: a rerun every hour would
            // prune the older all-firms backups, which are written (and pruned) before this loop.
            firmRepository.findAll().each { f ->
                try {
                    List<Long> ofFirm = []
                    writeBackup(firmDir(rootDir, f.id), dataPortabilityService.exportFirmCsvBundleFile(f.id, ofFirm), keep, ofFirm)
                } catch (Exception e) {
                    log.error("Auto-backup for firm {} failed: {}", f.id, e.message, e)
                }
            }
        } else {
            out = writeBackup(firmDir(rootDir, settings.firmId), dataPortabilityService.exportFirmCsvBundleFile(settings.firmId, leftOut), keep, leftOut)
        }

        settings.lastAutoBackupAt = new Date()
        firmSettingsRepository.save(settings)
        cachedBackupList = null
        return out
    }

    private static File firmDir(File rootDir, Long firmId) {
        return new File(rootDir, "firm-${firmId}")
    }

    private File writeBackup(File dir, File zip, int keep, List<Long> leftOut) {
        if (!dir.exists()) dir.mkdirs()
        String ts = new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date())
        File out = new File(dir, "${AUTO_BACKUP_PREFIX}${ts}${AUTO_BACKUP_SUFFIX}")
        // Under another name until it is complete: one cut off by a full disk must not count as a backup, or good ones are pruned for it.
        File part = new File(dir, "${out.name}.part")
        try {
            // Move the streamed export into the backup dir, then atomically rename within that dir.
            Files.move(zip.toPath(), part.toPath(), StandardCopyOption.REPLACE_EXISTING)
            Files.move(part.toPath(), out.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (IOException e) {
            part.delete()
            throw e
        } finally {
            zip.delete()     // no-op once the move has consumed it; cleans up the temp file on failure
        }
        log.info("Auto-backup written (CSV bundle): {}", out.absolutePath)
        if (leftOut) log.error("This backup lacks the files of documents {}; older backups are kept", leftOut)     // one of them may still hold the files
        else pruneOld(dir, keep)
        return out
    }

    /** List auto-backup files in the configured directory and its all-firms and firm-{id} folders,
     *  grouped by folder ("" = root), newest first within a folder. (Cached for 10s) */
    List<Map> listAutoBackups() {
        long now = System.currentTimeMillis()
        if (cachedBackupList != null && (now - lastCacheTime) < CACHE_TTL_MS) {
            return cachedBackupList
        }
        File root = autoBackupDir()
        List<File> dirs = [root] + ((root.listFiles({ f -> f.isDirectory() && f.name ==~ FOLDER_PATTERN } as FileFilter) ?: []) as List)
        List<Map> result = []
        dirs.each { dir ->
            String folder = dir == root ? "" : dir.name
            File[] files = dir.listFiles({ f -> f.name.startsWith(AUTO_BACKUP_PREFIX) && f.name.endsWith(AUTO_BACKUP_SUFFIX) } as FileFilter)
            (files ?: []).each { f -> result << [folder: folder, name: f.name, sizeBytes: f.length(), modified: new Date(f.lastModified())] }
        }
        result.sort { a, b -> (a.folder <=> b.folder) ?: (b.name <=> a.name) }
        cachedBackupList = result
        lastCacheTime = now
        return result
    }

    /** Invalidate the auto-backup list cache. Called when backups are created/deleted. */
    void invalidateBackupCache() {
        cachedBackupList = null
    }

    /** Resolve a filename to a File inside the auto-backup dir or one of its all-firms / firm-{id}
     *  folders (blank folder = root), rejecting path traversal.
     *  Returns null if the name or folder doesn't match the auto-backup naming convention. */
    File resolveAutoBackup(String filename, String folder = null) {
        if (!filename) return null
        if (!filename.startsWith(AUTO_BACKUP_PREFIX) || !filename.endsWith(AUTO_BACKUP_SUFFIX)) return null
        if (filename.contains("/") || filename.contains("\\") || filename.contains("..")) return null
        if (folder && !(folder ==~ FOLDER_PATTERN)) return null
        File dir = folder ? new File(autoBackupDir(), folder) : autoBackupDir()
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
