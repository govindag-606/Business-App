package com.trading.app.service
import groovy.transform.PackageScope
import com.trading.app.exception.RestoreFailedException
import com.trading.app.exception.ValidationException

import com.zaxxer.hikari.HikariDataSource
import org.flywaydb.core.Flyway
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import javax.sql.DataSource
import java.util.concurrent.locks.ReentrantLock
import java.util.zip.GZIPOutputStream
import java.util.zip.GZIPInputStream

/**
 * Backup / restore for the H2 database using its built-in SCRIPT and RUNSCRIPT commands.
 * SCRIPT writes a single SQL file containing DDL + INSERTs in dependency order (FK-safe).
 * RUNSCRIPT replays it.
 *
 * Restore is safety-netted: before applying the uploaded script, the current DB is dumped
 * to a recovery file; if the import fails halfway, the recovery is replayed so the user
 * is never left with a corrupt or half-loaded DB.
 *
 * All operations serialized through {@link #LOCK} so two simultaneous backups/restores
 * cannot interleave and corrupt each other.
 */
@Service
class DataPortabilityService {

    private static final Logger log = LoggerFactory.getLogger(DataPortabilityService.class)

    @PackageScope final DataSource dataSource

    // Null when a test builds the service by hand; restores then skip migration.
    @Autowired(required = false)
    Flyway flyway

    @Autowired(required = false)
    org.springframework.cache.CacheManager cacheManager

    DataPortabilityService(DataSource dataSource) {
        this.dataSource = dataSource
    }

    // JVM-wide lock — ponytail: single-user desktop app, one process = one lock is enough.
    private static final ReentrantLock LOCK = new ReentrantLock()

    /** Snapshot the full DB (DDL + data) as a SQL script. */
    byte[] exportSql() {
        LOCK.lock()
        try {
            File tmp = File.createTempFile("trading-export-", ".sql")
            try {
                runOnFreshConnection { s ->
                    s.execute("SCRIPT TO '${escape(tmp.absolutePath)}'")
                }
                return tmp.readBytes()
            } finally {
                tmp.delete()
            }
        } finally {
            LOCK.unlock()
        }
    }

    /** Export SQL script compressed with gzip. Reduces backup file size ~5-10x for text-heavy dumps. */
    byte[] exportSqlCompressed() {
        byte[] sql = exportSql()
        ByteArrayOutputStream baos = new ByteArrayOutputStream()
        new GZIPOutputStream(baos).withCloseable { gz ->
            gz.write(sql)
        }
        return baos.toByteArray()
    }

    /** Decompress gzip-compressed SQL if needed. Returns original bytes if not gzip. */
    private byte[] decompressIfGzipped(byte[] data) {
        if (data.length < 2) return data
        if (data[0] != (byte)0x1f || data[1] != (byte)0x8b) return data
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream()
            new GZIPInputStream(new ByteArrayInputStream(data)).withCloseable { gz ->
                byte[] buf = new byte[8192]
                int n
                while ((n = gz.read(buf)) > 0) baos.write(buf, 0, n)
            }
            return baos.toByteArray()
        } catch (Exception e) {
            return data
        }
    }

    /** Validate SQL script syntax before import. Checks for basic patterns. */
    void validateSqlScript(byte[] sql) {
        byte[] uncompressed = decompressIfGzipped(sql)
        if (!uncompressed || uncompressed.length == 0) throw new ValidationException("Empty file — nothing to import.")
        String script = new String(uncompressed, "UTF-8").toUpperCase()
        if (!script.contains("CREATE") && !script.contains("INSERT") && !script.contains("DROP")) {
            throw new ValidationException("File does not appear to be a valid SQL dump (missing CREATE/INSERT/DROP).")
        }
        if (!script.contains("TABLE")) {
            throw new ValidationException("File does not appear to contain table definitions.")
        }
    }

    void validateCsvBundle(byte[] zipData) {
        FullBackupBundle.validateCsvBundle(zipData)
    }

    /** Replace the entire DB with the contents of the uploaded SQL script.
     *  On failure, the previous state is restored from an auto-snapshot. */
    void importSql(byte[] sql) {
        byte[] uncompressed = decompressIfGzipped(sql)
        validateSqlScript(uncompressed)
        LOCK.lock()
        try {
            File restore = File.createTempFile("trading-restore-", ".sql")
            try {
                restore.bytes = uncompressed
                replaceDatabase { s ->
                    s.execute("DROP ALL OBJECTS")
                    s.execute("RUNSCRIPT FROM '${escape(restore.absolutePath)}'")
                    new BackupVersionService(flyway).upgradeRestored(s)
                }
                // Recycle every other pooled connection so they re-handshake against the new schema.
                // Without this, the next request that grabs a stale Hikari connection sees
                // "table not found" errors from its cached prepared statements.
                evictPooledConnections()
            } finally {
                restore.delete()
            }
        } finally {
            LOCK.unlock()
        }
    }

    /**
     * Vendor-neutral export: one CSV per table inside a ZIP, plus schema.sql (DDL) and manifest.json.
     * Works with ANY database: Postgres COPY FROM, MySQL LOAD DATA, SQLite, pandas, Excel, etc.
     * schema.sql contains CREATE TABLE statements so importer knows column names/types.
     *
     * This is the ONLY truly portable backup format. Use this. NEVER use exportSql().
     * H2's CSVWRITE function writes RFC-4180 CSV (comma sep, double-quote quoting).
     */
    byte[] exportCsvBundle(List<Long> leftOut = null) {
        File zip = exportCsvBundleFile(leftOut)
        try { return zip.bytes } finally { zip.delete() }
    }

    /** Same bundle streamed to a temp file on disk (never held whole in RAM). Caller deletes it. */
    File exportCsvBundleFile(List<Long> leftOut = null) {
        LOCK.lock()
        try {
            File tmpDir = File.createTempDir("trading-csv-")
            try {
                List<String> tables = []
                runAtOneMoment { s ->
                    tables.addAll(FullBackupBundle.listPublicTables(s))
                    FullBackupBundle.dumpTablesToCsv(tables, tmpDir, s)
                    BackupAttachments.copyInto(tmpDir, null, s, leftOut)
                }
                runOnFreshConnection { s -> FullBackupBundle.extractCreateStatements(tmpDir, s) }
                String checksum = FullBackupBundle.computeChecksum(tables.collect { new File(tmpDir, "${it}.csv") } + new File(tmpDir, "schema.sql"))
                FullBackupBundle.writeManifest(tmpDir, tables, checksum)
                return FullBackupBundle.zipDirectoryToFile(tmpDir)
            } finally {
                tmpDir.deleteDir()
            }
        } finally {
            LOCK.unlock()
        }
    }

    /**
     * Import CSV bundle (.zip): the file is checked completely before the database is touched, then replaces everything.
     * @return how many attached files are missing afterwards
     */
    int importCsvBundle(byte[] zipData) {
        FullBackupBundle.validateCsvBundle(zipData)

        LOCK.lock()
        try {
            File tmpDir = File.createTempDir("trading-csv-import-")
            try {
                try {
                    FullBackupBundle.extractZipTo(zipData, tmpDir)
                    FullBackupBundle.validateCsvBundleChecksum(new File(tmpDir, "manifest.json"), tmpDir.listFiles().findAll { it.name.endsWith(".csv") })
                    // A trial load in a throwaway in-memory DB finds everything else: bad SQL, unknown tables, a newer app's backup.
                    java.sql.DriverManager.getConnection("jdbc:h2:mem:check-${UUID.randomUUID()}", "sa", "").withCloseable { c ->
                        c.createStatement().withCloseable { s ->
                            FullBackupBundle.load(tmpDir, s)
                            new BackupVersionService(flyway).checkRestored(s)
                        }
                    }
                } catch (Exception e) {
                    throw new ValidationException("This backup cannot be restored. Nothing was changed. ${reason(e)}")
                }
                replaceDatabase { s ->
                    FullBackupBundle.dropAllPublicTables(s)
                    FullBackupBundle.load(tmpDir, s)
                    new BackupVersionService(flyway).upgradeRestored(s)
                }
                return dataSource.connection.withCloseable { c -> BackupAttachments.restore(tmpDir, null, null, c) }
            } finally {
                tmpDir.deleteDir()
            }
        } finally {
            LOCK.unlock()
            evictPooledConnections()
        }
    }

    static String missingFilesMessage(int missing) {
        "${missing} attached ${missing == 1 ? 'file is' : 'files are'} missing. Attach ${missing == 1 ? 'it' : 'them'} again on the bill."
    }

    /** Runs the change with a safety copy of the whole DB; on failure the copy is played back. */
    private void replaceDatabase(Closure<?> change) {
        File snapshot = snapshotCurrentDb()
        try {
            runOnFreshConnection(change)
        } catch (Throwable e) {     // also when the memory runs out half-way
            rollbackFromSnapshot(snapshot, e)
            snapshot.delete()
            throw new ValidationException("Import failed; the data from before is back. Cause: ${reason(e)}")
        }
        snapshot.delete()
    }

    /** H2 puts the statement with its values into the message, so a password hash could reach the screen or the log. */
    private static String reason(Throwable e) {
        e instanceof java.sql.SQLException ? "Database error ${e.errorCode}." : (e.message ?: e.class.simpleName)
    }

    /** Always beside the data and not in the folder the admin chose: after a restore that was cut off, that choice is lost. */
    static final File SAFETY_FOLDER = new File("./backups")
    File safetyFolder = SAFETY_FOLDER

    /** What to say at start when a safety copy is still there: it is deleted at the end of a restore. Null when there is none. */
    static String unfinishedRestore(File folder = SAFETY_FOLDER) {
        def copies = (folder.listFiles() ?: []).findAll { it.name ==~ /before-restore-.*\.sql/ }*.absolutePath.sort()
        return copies ? "WARNING: a restore did not finish. The data from before it is in ${copies.join(', ')}. " +
            "If the app does not start or something is missing, put it back before entering anything; the steps are in known-patterns.md." : null
    }

    private File snapshotCurrentDb() {
        File snapshot = null
        runOnFreshConnection { s ->
            File folder = safetyFolder.absoluteFile
            folder.mkdirs()
            snapshot = new File(folder, "before-restore-${new java.text.SimpleDateFormat('yyyyMMdd-HHmmss-SSS').format(new Date())}.sql")
            try {
                s.execute("SCRIPT TO '${escape(snapshot.path)}'")
            } catch (Exception e) {
                snapshot.delete()
                throw new IllegalStateException("No safety copy could be written to ${folder.path}. Nothing was changed. Check that folder and the free disk space.", e)
            }
        }
        return snapshot
    }

    private void rollbackFromSnapshot(File snapshot, Throwable cause) {
        log.warn("Import failed, restoring snapshot: {}", reason(cause))
        try {
            runOnFreshConnection { s ->
                s.execute("DROP ALL OBJECTS")   // the snapshot's CREATE statements fail on existing tables
                s.execute("RUNSCRIPT FROM '${escape(snapshot.absolutePath)}'")
            }
        } catch (Throwable e2) {
            log.error("Failed to restore from snapshot {}: {}", snapshot.absolutePath, reason(e2))
            throw new RestoreFailedException(
                "The restore failed and the old data could not be put back. Do not enter anything now. " +
                "A copy of the old data is saved at ${snapshot.absolutePath}.")
        }
    }

    /** Every table is read as it was at one moment, so a bill saved meanwhile is in the backup completely or not at all. */
    private void runAtOneMoment(Closure<?> body) {
        dataSource.connection.withCloseable { c ->
            int usual = c.transactionIsolation
            c.transactionIsolation = 6   // H2's SNAPSHOT; java.sql.Connection has no name for it
            c.autoCommit = false
            try {
                c.createStatement().withCloseable { s -> body.call(s) }
            } finally {
                c.rollback()
                c.autoCommit = true
                c.transactionIsolation = usual
            }
        }
    }

    /** Attached files that are gone from the disk; of every firm when firmId is null. */
    int missingFiles(Long firmId) {
        int missing = 0
        runOnFreshConnection { s -> missing = BackupAttachments.missing(firmId, s) }
        return missing
    }

    private void runOnFreshConnection(Closure<?> body) {
        dataSource.connection.withCloseable { c ->
            c.createStatement().withCloseable { s ->
                body.call(s)
            }
        }
    }

    private void evictPooledConnections() {
        // e.g. the list of closed years: a backup from before the close opens the year again
        cacheManager?.cacheNames?.each { cacheManager.getCache(it)?.clear() }
        if (dataSource instanceof HikariDataSource) {
            ((HikariDataSource) dataSource).getHikariPoolMXBean()?.softEvictConnections()
        }
        // Hibernate's @Entity metadata is class-derived (immutable); identity state is
        // restored via H2's "RESTART WITH N" in the dump. Post-restore JPA writes verified
        // by DataPortabilityFKIntegrityTest — no Spring restart needed.
    }

    static String escape(String path) {
        path.replace("'", "''")
    }

    // ==== Tenant-scoped (per-firm) export / import ====
    //
    // Tables listed in dependency order (parents before children). Used for both:
    //   - export CSVs (order doesn't matter, but keeping consistent is nice for humans)
    //   - import inserts (parents first — child FK values need remapped parent IDs)
    // Reverse this list for delete/purge (children first, no FK violations).
    //
    // Each entry has a `name` (SQL table) and `fks` (map of FK column name → referenced table name).
    // Column names are UPPERCASE because H2 uppercases identifiers by default.
    // NEW7 split: tenant-table metadata and source-ref remap moved to DataPortabilityTenantTables.
    private static final List<Map<String, Object>> TENANT_TABLES = DataPortabilityTenantTables.TENANT_TABLES

    static List<String> tenantTablesChildrenFirst() {
        DataPortabilityTenantTables.tenantTablesChildrenFirst()
    }

    /**
     * Export a single firm's data as a CSV bundle. Only tenant-owned tables are included.
     * Each CSV contains rows with FIRM_ID = firmId; the manifest records the
     * source firm's owner id so admins can trace what came from where.
     */
    byte[] exportFirmCsvBundle(Long firmId, List<Long> leftOut = null) {
        File zip = exportFirmCsvBundleFile(firmId, leftOut)
        try { return zip.bytes } finally { zip.delete() }
    }

    /** Same firm bundle streamed to a temp file on disk (never held whole in RAM). Caller deletes it. */
    File exportFirmCsvBundleFile(Long firmId, List<Long> leftOut = null) {
        if (firmId == null) throw new ValidationException("firmId is required")
        // Coerce to primitive so ${safeOwnerId} below is guaranteed numeric.
        // H2 CSVWRITE takes SQL as a string literal — no `?` binding available.
        long safeOwnerId = firmId.longValue()
        LOCK.lock()
        try {
            File tmpDir = File.createTempDir("trading-firm-csv-")
            try {
                List<String> tables = TENANT_TABLES.collect { it.name as String }
                runAtOneMoment { s ->
                    tables.each { t ->
                        File csv = new File(tmpDir, "${t}.csv")
                        // Filter each dump by owner. H2's CSVWRITE returns a numeric count; we ignore it.
                        s.execute("CALL CSVWRITE('${escape(csv.absolutePath)}', " +
                                  "'SELECT * FROM \"PUBLIC\".\"${t}\" WHERE FIRM_ID = ${safeOwnerId} ORDER BY ID', 'charset=UTF-8')")   // parents before the rows that point back at them
                    }
                    // AC-2 2026-12-31: every user attached to this firm is exported (filter by firm_id).
                    // Restore keeps a 1:N firm → users relationship intact.
                    File subUsersCsv = new File(tmpDir, "APP_USER.csv")
                    s.execute("CALL CSVWRITE('${escape(subUsersCsv.absolutePath)}', " +
                              "'SELECT * FROM \"PUBLIC\".\"APP_USER\" WHERE FIRM_ID = ${safeOwnerId}', 'charset=UTF-8')")
                    BackupAttachments.copyInto(tmpDir, safeOwnerId, s, leftOut)
                }
                FirmBackupBundle.writeFirmManifest(tmpDir, tables, firmId, flyway?.info()?.current()?.version?.toString())
                return FullBackupBundle.zipDirectoryToFile(tmpDir)
            } finally {
                tmpDir.deleteDir()   // was listFiles()+delete() — needs recursion for attachments/
            }
        } finally {
            LOCK.unlock()
        }
    }

    /**
     * Import a firm CSV bundle into the target firm. DESTRUCTIVE: existing rows for
     * targetFirmId are purged first; then source rows are re-inserted with FKs
     * remapped to new IDs so they can coexist with other firms in a shared DB.
     *
     * A failure rolls the transaction back; the full-DB snapshot is replayed only if that rollback fails.
     *
     * @param adminId the admin who restores: stands in for a global admin named in the staff history
     * @return how many attached files are missing afterwards
     */
    int importFirmCsvBundle(byte[] zipData, Long targetFirmId, Long adminId = null) {
        if (targetFirmId == null) throw new ValidationException("targetFirmId is required")
        if (!zipData || zipData.length == 0) throw new ValidationException("Empty file — nothing to import.")

        LOCK.lock()
        try {
            File tmpDir = File.createTempDir("trading-firm-import-")
            try {
                FullBackupBundle.extractZipTo(zipData, tmpDir)
                new BackupVersionService(flyway).upgradeFirmBundle(tmpDir, TENANT_TABLES.collect { it.name as String })
                FirmBackupBundle.verifyFirmBundleTables(tmpDir)

                Map<String, Map<Long, Long>> remap = [:]
                File snapshot = snapshotCurrentDb()
                boolean txRollbackFailed = false
                try {
                    dataSource.connection.withCloseable { conn ->
                        conn.autoCommit = false
                        try {
                            FirmBackupBundle.requireFreeLogins(conn, tmpDir, targetFirmId)
                            FirmBackupBundle.purgeFirm(conn, tmpDir, targetFirmId)
                            if (new File(tmpDir, "APP_USER.csv").exists()) FirmBackupBundle.purgeSubUsers(conn, targetFirmId)
                            FirmBackupBundle.importSubUsersFromCsv(conn, tmpDir, targetFirmId, remap)
                            TENANT_TABLES.each { tableSpec ->
                                FirmBackupBundle.importTableFromCsv(conn, tmpDir, tableSpec, targetFirmId, remap, adminId)
                            }
                            conn.commit()
                        } catch (Throwable e) {
                            try { conn.rollback() } catch (ignored) { txRollbackFailed = true }
                            throw e
                        }
                    }
                } catch (Throwable e) {
                    if (txRollbackFailed) rollbackFromSnapshot(snapshot, e)
                    snapshot.delete()
                    if (e instanceof IllegalStateException) throw e
                    throw new ValidationException("Firm import failed and rolled back: ${reason(e)}")
                }
                snapshot.delete()
                // Files on disk come after the commit: one that cannot be copied does not undo the restore, it is counted.
                return dataSource.connection.withCloseable { c -> BackupAttachments.restore(tmpDir, targetFirmId, remap['DOCUMENT'] ?: [:], c) }
            } finally {
                tmpDir.deleteDir()
            }
        } finally {
            LOCK.unlock()
            evictPooledConnections()
        }
    }
}
