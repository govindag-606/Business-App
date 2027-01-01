package com.trading.app.service
import groovy.transform.PackageScope
import com.trading.app.exception.ValidationException

import com.fasterxml.jackson.databind.ObjectMapper
import com.zaxxer.hikari.HikariDataSource
import org.flywaydb.core.Flyway
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import javax.sql.DataSource
import java.util.concurrent.locks.ReentrantLock
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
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

    /** Validate CSV bundle (.zip) before import. Checks for required files. */
    void validateCsvBundle(byte[] zipData) {
        if (!zipData || zipData.length == 0) throw new ValidationException("Empty file — nothing to import.")

        List<String> files = []
        try {
            new java.util.zip.ZipInputStream(new ByteArrayInputStream(zipData)).withCloseable { zip ->
                java.util.zip.ZipEntry entry
                while ((entry = zip.nextEntry) != null) {
                    files << entry.name
                }
            }
        } catch (Exception e) {
            throw new ValidationException("Invalid ZIP file: ${e.message}")
        }

        if (!files.contains("schema.sql")) throw new ValidationException("Missing schema.sql in bundle")
        if (files.findAll { it.endsWith(".csv") }.size() == 0) throw new ValidationException("No CSV files found in bundle")
        if (!files.contains("manifest.json")) throw new ValidationException("Missing manifest.json in bundle")
    }

    /** Replace the entire DB with the contents of the uploaded SQL script.
     *  On failure, the previous state is restored from an auto-snapshot. */
    void importSql(byte[] sql) {
        byte[] uncompressed = decompressIfGzipped(sql)
        validateSqlScript(uncompressed)
        LOCK.lock()
        try {
            File restore  = File.createTempFile("trading-restore-",  ".sql")
            File recovery = File.createTempFile("trading-recovery-", ".sql")
            try {
                restore.bytes = uncompressed
                String restorePath  = escape(restore.absolutePath)
                String recoveryPath = escape(recovery.absolutePath)
                runOnFreshConnection { s ->
                    s.execute("SCRIPT TO '${recoveryPath}'")
                    try {
                        s.execute("DROP ALL OBJECTS")
                        s.execute("RUNSCRIPT FROM '${restorePath}'")
                        new BackupVersionService(flyway).upgradeRestored(s)
                    } catch (Exception e) {
                        try {
                            s.execute("DROP ALL OBJECTS")
                            s.execute("RUNSCRIPT FROM '${recoveryPath}'")
                        } catch (Exception rollback) {
                            throw new ValidationException(
                                "Import failed AND rollback failed. DB may be in an inconsistent state. " +
                                "Original error: ${e.message}. Rollback error: ${rollback.message}", e)
                        }
                        throw new ValidationException("Import failed; previous DB has been restored. Cause: ${e.message}", e)
                    }
                }
                // Recycle every other pooled connection so they re-handshake against the new schema.
                // Without this, the next request that grabs a stale Hikari connection sees
                // "table not found" errors from its cached prepared statements.
                evictPooledConnections()
            } finally {
                restore.delete()
                recovery.delete()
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
    byte[] exportCsvBundle() {
        LOCK.lock()
        try {
            File tmpDir = File.createTempDir("trading-csv-")
            try {
                List<String> tables = []
                runOnFreshConnection { s ->
                    tables.addAll(FullBackupBundle.listPublicTables(s))
                    FullBackupBundle.dumpTablesToCsv(tables, tmpDir, s)
                }
                runOnFreshConnection { s -> FullBackupBundle.extractCreateStatements(tmpDir, s) }
                String checksum = FullBackupBundle.computeChecksum(tables.collect { new File(tmpDir, "${it}.csv") } + new File(tmpDir, "schema.sql"))
                FullBackupBundle.writeManifest(tmpDir, tables, checksum)
                return zipDirectory(tmpDir)
            } finally {
                tmpDir.listFiles()?.each { it.delete() }
                tmpDir.delete()
            }
        } finally {
            LOCK.unlock()
        }
    }

    private byte[] zipDirectory(File tmpDir) {
        ByteArrayOutputStream baos = new ByteArrayOutputStream()
        new ZipOutputStream(baos).withCloseable { zip ->
            java.nio.file.Path root = tmpDir.toPath()
            tmpDir.eachFileRecurse(groovy.io.FileType.FILES) { f ->
                String name = root.relativize(f.toPath()).toString().replace(File.separatorChar, (char) '/')
                zip.putNextEntry(new ZipEntry(name))
                zip.write(f.bytes)
                zip.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    /** Import CSV bundle (.zip): extract, recreate schema, load data. On failure, restore from snapshot. */
    void importCsvBundle(byte[] zipData) {
        if (!zipData || zipData.length == 0) throw new ValidationException("Empty file — nothing to import.")

        LOCK.lock()
        try {
            File restore = File.createTempFile("trading-restore-", ".sql")
            try {
                snapshotCurrentDb(restore)

                File tmpDir = File.createTempDir("trading-csv-import-")
                try {
                    extractZipTo(zipData, tmpDir)

                    File manifestFile = new File(tmpDir, "manifest.json")
                    if (manifestFile.exists()) {
                        FullBackupBundle.validateCsvBundleChecksum(manifestFile, tmpDir.listFiles()?.findAll { it.name.endsWith(".csv") } ?: [])
                    }

                    File schemaFile = new File(tmpDir, "schema.sql")
                    if (!schemaFile.exists()) throw new ValidationException("Missing schema.sql in ZIP")

                    runOnFreshConnection { s ->
                        FullBackupBundle.dropAllPublicTables(s)
                        FullBackupBundle.recreateSchema(schemaFile, s)
                        FullBackupBundle.loadCsvsIntoTables(tmpDir, s)
                        FullBackupBundle.recreateSchema(schemaFile, s, true)   // constraints last: CSVs load in no FK order
                        new BackupVersionService(flyway).upgradeRestored(s)
                    }
                } catch (Exception e) {
                    rollbackFromSnapshot(restore, e)
                    throw new ValidationException("Import failed and rolled back: ${e.message}")
                } finally {
                    tmpDir.listFiles()?.each { it.delete() }
                    tmpDir.delete()
                }
            } finally {
                restore.delete()
            }
        } finally {
            LOCK.unlock()
            evictPooledConnections()
        }
    }

    private void snapshotCurrentDb(File destination) {
        // Snapshot current state before import
        runOnFreshConnection { s -> s.execute("SCRIPT TO '${escape(destination.absolutePath)}'") }
    }

    private void extractZipTo(byte[] zipData, File tmpDir) {
        new java.util.zip.ZipInputStream(new ByteArrayInputStream(zipData)).withCloseable { zip ->
            java.util.zip.ZipEntry entry
            while ((entry = zip.nextEntry) != null) {
                File f = new File(tmpDir, entry.name).canonicalFile
                // Zip-slip guard: the entry name is untrusted and must stay inside tmpDir.
                if (!f.toPath().startsWith(tmpDir.canonicalFile.toPath()) || f == tmpDir.canonicalFile) {
                    throw new ValidationException("Invalid entry in ZIP: ${entry.name}")
                }
                if (!entry.isDirectory()) {
                    f.parentFile?.mkdirs()
                    f.withOutputStream { out ->
                        out.write(zip.readAllBytes())
                    }
                }
            }
        }
    }

    private void rollbackFromSnapshot(File snapshot, Exception cause) {
        // Restore on failure
        log.warn("CSV import failed, restoring snapshot: {}", cause.message)
        try {
            runOnFreshConnection { s ->
                s.execute("DROP ALL OBJECTS")   // the snapshot's CREATE statements fail on existing tables
                s.execute("RUNSCRIPT FROM '${escape(snapshot.absolutePath)}'")
            }
        } catch (Exception e2) {
            log.error("Failed to restore from snapshot: {}", e2.message)
            throw new ValidationException(
                "Import failed AND rollback failed. DB may be in an inconsistent state. " +
                "Original error: ${cause.message}. Rollback error: ${e2.message}", cause)
        }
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
    byte[] exportFirmCsvBundle(Long firmId) {
        if (firmId == null) throw new ValidationException("firmId is required")
        // Coerce to primitive so ${safeOwnerId} below is guaranteed numeric.
        // H2 CSVWRITE takes SQL as a string literal — no `?` binding available.
        long safeOwnerId = firmId.longValue()
        LOCK.lock()
        try {
            File tmpDir = File.createTempDir("trading-firm-csv-")
            try {
                List<String> tables = TENANT_TABLES.collect { it.name as String }
                runOnFreshConnection { s ->
                    tables.each { t ->
                        File csv = new File(tmpDir, "${t}.csv")
                        // Filter each dump by owner. H2's CSVWRITE returns a numeric count; we ignore it.
                        s.execute("CALL CSVWRITE('${escape(csv.absolutePath)}', " +
                                  "'SELECT * FROM \"PUBLIC\".\"${t}\" WHERE FIRM_ID = ${safeOwnerId} ORDER BY ID')")   // parents before the rows that point back at them
                    }
                    // AC-2 2026-12-31: every user attached to this firm is exported (filter by firm_id).
                    // Restore keeps a 1:N firm → users relationship intact.
                    File subUsersCsv = new File(tmpDir, "APP_USER.csv")
                    s.execute("CALL CSVWRITE('${escape(subUsersCsv.absolutePath)}', " +
                              "'SELECT * FROM \"PUBLIC\".\"APP_USER\" WHERE FIRM_ID = ${safeOwnerId}')")
                }
                FirmBackupBundle.writeFirmManifest(tmpDir, tables, firmId, flyway?.info()?.current()?.version?.toString())
                runOnFreshConnection { s -> FirmBackupBundle.copyAttachmentsForFirm(tmpDir, safeOwnerId, s) }   // SG67
                return zipDirectory(tmpDir)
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
     */
    void importFirmCsvBundle(byte[] zipData, Long targetFirmId) {
        if (targetFirmId == null) throw new ValidationException("targetFirmId is required")
        if (!zipData || zipData.length == 0) throw new ValidationException("Empty file — nothing to import.")

        LOCK.lock()
        try {
            File snapshot = File.createTempFile("trading-firm-restore-", ".sql")
            File tmpDir   = File.createTempDir("trading-firm-import-")
            try {
                snapshotCurrentDb(snapshot)
                extractZipTo(zipData, tmpDir)
                new BackupVersionService(flyway).upgradeFirmBundle(tmpDir, TENANT_TABLES.collect { it.name as String })
                FirmBackupBundle.verifyFirmBundleTables(tmpDir)

                Map<String, Map<Long, Long>> remap = [:]
                // AC-2: seed APP_USER remap with the firm owner's own id so audit rows whose
                // CHANGED_BY_USER_ID was the firm owner map to the new owner on restore.
                Long sourceFirmId = FirmBackupBundle.readSourceFirmFromManifest(tmpDir)
                if (sourceFirmId != null) {
                    remap['APP_USER'] = [(sourceFirmId): targetFirmId] as HashMap
                }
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
                                FirmBackupBundle.importTableFromCsv(conn, tmpDir, tableSpec, targetFirmId, remap)
                            }
                            conn.commit()
                        } catch (Exception e) {
                            try { conn.rollback() } catch (ignored) { txRollbackFailed = true }
                            throw e
                        }
                    }
                } catch (Exception e) {
                    if (txRollbackFailed) rollbackFromSnapshot(snapshot, e)
                    if (e instanceof IllegalStateException) throw e
                    throw new ValidationException("Firm import failed and rolled back: ${e.message}", e)
                }
                // SG67: attachments are side data (files on disk), restored after the TX commits.
                // A failure here does not roll the DB back; it is logged and the row keeps the
                // original export-side path, which the user can fix by re-uploading the bill.
                try {
                    runOnFreshConnection { s -> FirmBackupBundle.restoreAttachmentsForFirm(tmpDir, targetFirmId, remap, s) }
                } catch (Exception e) {
                    log.warn("Firm import: attachment restore failed partially: {}", e.message)
                }
            } finally {
                tmpDir.deleteDir()   // was listFiles()+delete() — needs recursion for attachments/
                snapshot.delete()
            }
        } finally {
            LOCK.unlock()
            evictPooledConnections()
        }
    }
}
