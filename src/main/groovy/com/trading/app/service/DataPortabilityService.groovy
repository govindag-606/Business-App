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
import java.time.Instant
import java.util.concurrent.locks.ReentrantLock
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.GZIPInputStream
import java.security.MessageDigest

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
                    tables.addAll(listPublicTables(s))
                    dumpTablesToCsv(tables, tmpDir, s)
                }
                extractCreateStatements(tmpDir)
                String checksum = computeChecksum(tables.collect { new File(tmpDir, "${it}.csv") } + new File(tmpDir, "schema.sql"))
                writeManifest(tmpDir, tables, checksum)
                return zipDirectory(tmpDir)
            } finally {
                tmpDir.listFiles()?.each { it.delete() }
                tmpDir.delete()
            }
        } finally {
            LOCK.unlock()
        }
    }

    private List<String> listPublicTables(java.sql.Statement s) {
        List<String> tables = []
        s.executeQuery("""SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES
                          WHERE TABLE_SCHEMA = 'PUBLIC' AND TABLE_TYPE = 'BASE TABLE'
                          ORDER BY TABLE_NAME""").withCloseable { rs ->
            while (rs.next()) tables << rs.getString(1)
        }
        return tables
    }

    private void dumpTablesToCsv(List<String> tables, File tmpDir, java.sql.Statement s) {
        tables.each { t ->
            File csv = new File(tmpDir, "${t}.csv")
            s.execute("CALL CSVWRITE('${escape(csv.absolutePath)}', 'SELECT * FROM \"PUBLIC\".\"${t}\"')")
        }
    }

    /** Runs SCRIPT TO and filters to only CREATE statements, writing schema.sql into tmpDir. */
    private File extractCreateStatements(File tmpDir) {
        // Export schema DDL via SCRIPT (H2 includes DROP statements which we'll remove)
        File schemaTmp = File.createTempFile("trading-schema-", ".sql")
        try {
            runOnFreshConnection { s ->
                s.execute("SCRIPT TO '${escape(schemaTmp.absolutePath)}'")
            }
            // Keep CREATE and ALTER TABLE (primary/unique/foreign keys); drop the INSERTs and DROP statements
            String fullScript = new String(schemaTmp.readBytes(), "UTF-8")
            List<String> createStatements = fullScript.split(";").findAll { line ->
                String stmt = line.trim().toUpperCase()
                stmt.startsWith("CREATE") || stmt.startsWith("ALTER TABLE")
            }.collect { it.trim() + ";" }
            File schema = new File(tmpDir, "schema.sql")
            schema.text = createStatements.join("\n")
            return schema
        } finally {
            schemaTmp.delete()
        }
    }

    private String computeChecksum(List<File> files) {
        // Calculate SHA256 checksum of all data files (for integrity verification)
        MessageDigest md = MessageDigest.getInstance("SHA-256")
        files.each { f -> md.update(f.readBytes()) }
        return md.digest().encodeHex().toString()
    }

    private File writeManifest(File tmpDir, List<String> tables, String checksum) {
        File manifest = new File(tmpDir, "manifest.json")
        manifest.text = """{
  "app": "trading-app",
  "format": "csv-per-table-v1",
  "schemaVersion": "1.0",
  "exportedAt": "${Instant.now()}",
  "checksum": "sha256:${checksum}",
  "description": "Vendor-neutral CSV backup. Import via: Postgres COPY FROM, MySQL LOAD DATA, SQLite, pandas, Excel, or any DB with CSV support.",
  "files": {
    "schema.sql": "CREATE TABLE statements (DDL) — defines columns, types, constraints",
    "*.csv": "Table data as RFC-4180 CSV — load with your database COPY/LOAD DATA command",
    "manifest.json": "This file with metadata and checksum"
  },
  "tables": ${tables.collect { "\"${it}\"" }}
}
"""
        return manifest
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

    // SG67 (owner-approved 2026-12-30): include DOCUMENT attachments in firm backups.
    // Lays files under attachments/<docId>/<basename> inside tmpDir so zipDirectory picks them up.
    // The subdir carries the old document id; import reads it back and remaps to the new id.
    private void copyAttachmentsForFirm(File tmpDir, long firmId) {
        File attachRoot = new File(tmpDir, "attachments")
        runOnFreshConnection { s ->
            def rs = s.executeQuery("SELECT ID, STORAGE_PATH FROM \"PUBLIC\".\"DOCUMENT\" WHERE FIRM_ID = ${firmId}")
            try {
                while (rs.next()) {
                    long docId = rs.getLong("ID")
                    String path = rs.getString("STORAGE_PATH")
                    if (!path) continue
                    File src = new File(path)
                    if (!src.exists() || !src.isFile()) {
                        log.warn("Attachment for document {} missing on disk at {}; skipping", docId, path)
                        continue
                    }
                    File dstDir = new File(attachRoot, docId.toString())
                    dstDir.mkdirs()
                    java.nio.file.Files.copy(src.toPath(), new File(dstDir, src.name).toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                }
            } finally {
                rs.close()
            }
        }
    }

    // SG67 restore side: after the CSV insert has committed (remap populated),
    // copy each attachments/<oldDocId>/<basename> to ./documents/restored/<newDocId>/<basename>
    // and UPDATE the inserted DOCUMENT row's STORAGE_PATH.
    private void restoreAttachmentsForFirm(File tmpDir, long targetFirmId,
                                           Map<String, Map<Long, Long>> remap) {
        File attachRoot = new File(tmpDir, "attachments")
        if (!attachRoot.exists() || !attachRoot.isDirectory()) return
        Map<Long, Long> docRemap = remap['DOCUMENT'] ?: [:]
        File localRoot = new File("./documents/restored")
        runOnFreshConnection { s ->
            attachRoot.listFiles({ File f -> f.isDirectory() } as java.io.FileFilter)?.each { File oldDir ->
                Long oldId = oldDir.name.isLong() ? oldDir.name as Long : null
                if (oldId == null) return
                Long newId = docRemap[oldId]
                if (newId == null) {
                    log.warn("Firm import: attachment for old document id {} has no remap entry; skipping", oldId)
                    return
                }
                File newDir = new File(localRoot, newId.toString())
                newDir.mkdirs()
                File[] files = oldDir.listFiles({ File f -> f.isFile() } as java.io.FileFilter)
                if (files == null || files.length == 0) return
                File srcFile = files[0]
                File dstFile = new File(newDir, srcFile.name)
                java.nio.file.Files.copy(srcFile.toPath(), dstFile.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                s.execute("UPDATE \"PUBLIC\".\"DOCUMENT\" SET STORAGE_PATH = '${escape(dstFile.absolutePath)}' " +
                          "WHERE ID = ${newId} AND FIRM_ID = ${targetFirmId}")
            }
        }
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
                        validateCsvBundleChecksum(manifestFile, tmpDir.listFiles()?.findAll { it.name.endsWith(".csv") } ?: [])
                    }

                    File schemaFile = new File(tmpDir, "schema.sql")
                    if (!schemaFile.exists()) throw new ValidationException("Missing schema.sql in ZIP")

                    runOnFreshConnection { s ->
                        dropAllPublicTables(s)
                        recreateSchema(schemaFile, s)
                        loadCsvsIntoTables(tmpDir, s)
                        recreateSchema(schemaFile, s, true)   // constraints last: CSVs load in no FK order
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

    private void dropAllPublicTables(java.sql.Statement s) {
        // Drop existing tables before recreating schema (CASCADE to handle FK dependencies)
        s.executeQuery("SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA = 'PUBLIC' AND TABLE_TYPE = 'BASE TABLE'").withCloseable { rs ->
            List<String> tables = []
            while (rs.next()) tables << rs.getString(1)
            tables.each { t -> s.execute("DROP TABLE IF EXISTS \"PUBLIC\".\"${t}\" CASCADE") }
        }
    }

    private void recreateSchema(File schemaFile, java.sql.Statement s, boolean constraints = false) {
        // Execute schema DDL: the ALTER TABLE statements when constraints, everything else otherwise
        String schema = schemaFile.text
        schema.split(";").each { stmt ->
            String sql = stmt.trim()
            if (sql && sql.toUpperCase().startsWith("ALTER TABLE") == constraints) s.execute(sql)
        }
    }

    private void loadCsvsIntoTables(File tmpDir, java.sql.Statement s) {
        // Load CSV data into tables using H2's CSVREAD
        List<String> tables = listPublicTables(s)
        tmpDir.listFiles()?.each { f ->
            if (f.name.endsWith(".csv")) {
                String table = f.name.replaceFirst(/\.csv$/, "")
                // The file name is untrusted and goes into the SQL: it must be a real table.
                if (!tables.contains(table)) throw new ValidationException("Unknown table in backup: ${f.name}")
                s.execute("INSERT INTO \"PUBLIC\".\"${table}\" SELECT * FROM CSVREAD('${escape(f.absolutePath)}')")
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

    private void validateCsvBundleChecksum(File manifestFile, List<File> csvFiles) {
        ObjectMapper mapper = new ObjectMapper()
        Map manifest = mapper.readValue(manifestFile, Map.class)
        String expectedChecksum = manifest.checksum?.replaceFirst("sha256:", "")

        if (!expectedChecksum) {
            log.warn("No checksum found in manifest, skipping validation")
            return
        }

        MessageDigest md = MessageDigest.getInstance("SHA-256")
        def schemaFiles = manifestFile.parentFile.listFiles()?.findAll { it.name == "schema.sql" } ?: []
        // Hash in the manifest's table order, as export does; listFiles() order is arbitrary.
        List<File> ordered = csvFiles.sort(false) { manifest.tables?.indexOf(it.name - '.csv') }
        (ordered + schemaFiles).each { f ->
            if (f?.exists()) md.update(f.readBytes())
        }
        String computedChecksum = md.digest().encodeHex().toString()

        if (computedChecksum != expectedChecksum) {
            throw new ValidationException(
                "Backup checksum mismatch: data may be corrupted. " +
                "Expected: ${expectedChecksum}, got: ${computedChecksum}")
        }
        log.info("Backup checksum validated successfully")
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

    private static String escape(String path) {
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
    private static final Map<String, String> SOURCE_REF_TABLES = DataPortabilityTenantTables.SOURCE_REF_TABLES

    static List<String> tenantTablesChildrenFirst() {
        DataPortabilityTenantTables.tenantTablesChildrenFirst()
    }

    private static String remapSourceRef(String ref, Map<String, Map<Long, Long>> remap) {
        DataPortabilityTenantTables.remapSourceRef(ref, remap)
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
                writeFirmManifest(tmpDir, tables, firmId)
                copyAttachmentsForFirm(tmpDir, safeOwnerId)   // SG67
                return zipDirectory(tmpDir)
            } finally {
                tmpDir.deleteDir()   // was listFiles()+delete() — needs recursion for attachments/
            }
        } finally {
            LOCK.unlock()
        }
    }

    private void writeFirmManifest(File tmpDir, List<String> tables, Long sourceFirmId) {
        File manifest = new File(tmpDir, "manifest.json")
        String schemaVersion = flyway?.info()?.current()?.version?.toString()
        manifest.text = """{
  "app": "trading-app",
  "format": "firm-csv-v1",
  "sourceFirmId": ${sourceFirmId},
  "schemaVersion": ${schemaVersion ? "\"${schemaVersion}\"" : 'null'},
  "exportedAt": "${Instant.now()}",
  "tables": ${tables.collect { "\"${it}\"" }}
}
"""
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
                verifyFirmBundleTables(tmpDir)

                Map<String, Map<Long, Long>> remap = [:]
                // AC-2: seed APP_USER remap with the firm owner's own id so audit rows whose
                // CHANGED_BY_USER_ID was the firm owner map to the new owner on restore.
                Long sourceFirmId = readSourceFirmFromManifest(tmpDir)
                if (sourceFirmId != null) {
                    remap['APP_USER'] = [(sourceFirmId): targetFirmId] as HashMap
                }
                boolean txRollbackFailed = false
                try {
                    dataSource.connection.withCloseable { conn ->
                        conn.autoCommit = false
                        try {
                            requireFreeLogins(conn, tmpDir, targetFirmId)
                            purgeFirm(conn, tmpDir, targetFirmId)
                            if (new File(tmpDir, "APP_USER.csv").exists()) purgeSubUsers(conn, targetFirmId)
                            importSubUsersFromCsv(conn, tmpDir, targetFirmId, remap)
                            TENANT_TABLES.each { tableSpec ->
                                importTableFromCsv(conn, tmpDir, tableSpec, targetFirmId, remap)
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
                    restoreAttachmentsForFirm(tmpDir, targetFirmId, remap)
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

    private void verifyFirmBundleTables(File tmpDir) {
        File manifest = new File(tmpDir, "manifest.json")
        if (!manifest.exists()) throw new ValidationException("Missing manifest.json — not a firm backup ZIP")
        Map m = new ObjectMapper().readValue(manifest, Map.class)
        if (m.format != "firm-csv-v1") {
            throw new ValidationException("Wrong bundle format: expected firm-csv-v1, got ${m.format}")
        }
        TENANT_TABLES.each { t ->
            File csv = new File(tmpDir, "${t.name}.csv")
            if (!csv.exists()) {
                if (t.optional) return
                throw new ValidationException("Missing ${t.name}.csv in firm backup")
            }
            validateCsvStructure(csv, t.name as String)
        }
    }

    private void validateCsvStructure(File csvFile, String tableName) {
        try {
            org.apache.commons.csv.CSVParser parser = org.apache.commons.csv.CSVParser.parse(
                csvFile, java.nio.charset.StandardCharsets.UTF_8,
                org.apache.commons.csv.CSVFormat.RFC4180.builder().setHeader().setSkipHeaderRecord(true).build())
            try {
                List<String> headers = parser.headerNames
                if (!headers.contains("ID") || !headers.contains("FIRM_ID")) {
                    throw new ValidationException("${tableName}.csv missing required columns: ID or FIRM_ID")
                }
                int rowCount = 0
                for (org.apache.commons.csv.CSVRecord row : parser) {
                    rowCount++
                    // Validate ID is numeric
                    String id = row.get("ID")
                    if (!id?.isNumber()) {
                        throw new ValidationException("${tableName}.csv row ${rowCount}: invalid ID '${id}'")
                    }
                    // Validate firm_id is numeric
                    String owner = row.get("FIRM_ID")
                    if (!owner?.isNumber()) {
                        throw new ValidationException("${tableName}.csv row ${rowCount}: invalid FIRM_ID '${owner}'")
                    }
                }
                log.info("CSV validation passed: ${tableName} — ${rowCount} rows")
            } finally {
                parser.close()
            }
        } catch (Exception e) {
            if (e instanceof ValidationException) throw e
            throw new ValidationException("Failed to validate ${tableName}.csv: ${e.message}")
        }
    }

    /**
     * Delete existing rows for targetFirmId, children first. An older bundle may lack a table: its rows still go when they
     * point at records being replaced (a note at its bill), and stay when they stand alone (addresses, bill counter)
     * or belong to the logins, which such a bundle does not replace either.
     */
    private static final Set<String> STAND_ALONE_TABLES = ['SAVED_ADDRESS', 'INVOICE_COUNTER', 'USER_CAPABILITY', 'PERMISSION_AUDIT'] as Set

    private void purgeFirm(java.sql.Connection conn, File tmpDir, Long targetFirmId) {
        // Table name is a constant from TENANT_TABLES; owner id is bound via `?`.
        TENANT_TABLES.reverse().each { t ->
            if (STAND_ALONE_TABLES.contains(t.name) && !new File(tmpDir, "${t.name}.csv").exists()) return
            conn.prepareStatement("DELETE FROM \"PUBLIC\".\"${t.name}\" WHERE FIRM_ID = ?").withCloseable { ps ->
                ps.setLong(1, targetFirmId)
                ps.executeUpdate()
            }
        }
    }

    /** Hard-delete every user attached to the target firm. Capability and audit rows for these
     *  users were already removed by purgeFirm (via FIRM_ID) so no FK violation. */
    private void purgeSubUsers(java.sql.Connection conn, Long targetFirmId) {
        conn.prepareStatement("DELETE FROM \"PUBLIC\".\"APP_USER\" WHERE FIRM_ID = ?").withCloseable { ps ->
            ps.setLong(1, targetFirmId)
            ps.executeUpdate()
        }
    }

    /** Logins are unique across firms, so a backup cannot go into firm B while firm A still uses the same logins. */
    private static void requireFreeLogins(java.sql.Connection conn, File tmpDir, Long targetFirmId) {
        File csvFile = new File(tmpDir, "APP_USER.csv")
        if (!csvFile.exists()) return
        def format = org.apache.commons.csv.CSVFormat.RFC4180.builder().setHeader().setSkipHeaderRecord(true).build()
        List<String> logins = org.apache.commons.csv.CSVParser.parse(csvFile, java.nio.charset.StandardCharsets.UTF_8, format)
            .withCloseable { parser -> parser.records.collect { it.get("USERNAME") } }
        conn.prepareStatement("SELECT 1 FROM \"PUBLIC\".\"APP_USER\" WHERE USERNAME = ? AND (FIRM_ID IS NULL OR FIRM_ID <> ?)").withCloseable { ps ->
            logins.each { String login ->
                ps.setString(1, login)
                ps.setLong(2, targetFirmId)
                ps.executeQuery().withCloseable { found ->
                    if (found.next()) throw new IllegalStateException("The login '${login}' in this backup is still used by another firm here. Restore the backup into that firm, or delete that firm first.")
                }
            }
        }
    }

    /** Load APP_USER.csv (every user of the source firm) and insert each row with firm_id
     *  rewritten to targetFirmId. Populates remap['APP_USER'] so USER_CAPABILITY and
     *  PERMISSION_AUDIT FK columns can resolve in the main TENANT_TABLES loop. */
    private void importSubUsersFromCsv(java.sql.Connection conn, File tmpDir,
                                       Long targetFirmId,
                                       Map<String, Map<Long, Long>> remap) {
        File csvFile = new File(tmpDir, "APP_USER.csv")
        if (!csvFile.exists()) return  // older backups that predate AC-2

        Map<Long, Long> myRemap = remap['APP_USER'] ?: [:]
        remap['APP_USER'] = myRemap

        org.apache.commons.csv.CSVParser parser = org.apache.commons.csv.CSVParser.parse(
            csvFile, java.nio.charset.StandardCharsets.UTF_8,
            org.apache.commons.csv.CSVFormat.RFC4180.builder().setHeader().setSkipHeaderRecord(true).build())
        try {
            List<String> allCols = parser.headerNames.collect { it.toUpperCase() }
            int idIdx     = allCols.indexOf("ID")
            int firmIdx   = allCols.indexOf("FIRM_ID")
            if (idIdx < 0 || firmIdx < 0) {
                throw new ValidationException("APP_USER.csv missing ID or FIRM_ID column")
            }

            Set<String> tableCols = currentColumns(conn, "APP_USER")
            List<Integer> insertColIndices = (0..<allCols.size()).findAll {
                it != idIdx && tableCols.contains(allCols[it])
            }
            List<String>  insertColNames = insertColIndices.collect { allCols[it] }
            String colList = insertColNames.collect { "\"${it}\"" }.join(", ")
            String placeholders = (["?"] * insertColNames.size()).join(", ")
            String insertSql = "INSERT INTO \"PUBLIC\".\"APP_USER\" (${colList}) VALUES (${placeholders})"

            java.sql.PreparedStatement ps = conn.prepareStatement(insertSql, ['ID'] as String[])
            try {
                int count = 0
                for (org.apache.commons.csv.CSVRecord row : parser) {
                    Long sourceId = Long.valueOf(row.get(idIdx))
                    insertColIndices.eachWithIndex { srcIdx, dstIdx ->
                        String colName = allCols[srcIdx]
                        String rawVal  = row.get(srcIdx)
                        Object bound
                        if (colName == "FIRM_ID") {
                            // Always rewrite to the target firm — the source value could be any firm's id
                            // in a cross-firm admin restore.
                            bound = targetFirmId
                        } else {
                            bound = (rawVal == null || rawVal.isEmpty()) ? null : rawVal
                        }
                        ps.setObject(dstIdx + 1, bound)
                    }
                    ps.executeUpdate()
                    java.sql.ResultSet keys = ps.getGeneratedKeys()
                    if (keys.next()) {
                        myRemap[sourceId] = keys.getLong(1)
                    }
                    keys.close()
                    count++
                }
                log.info("Firm import: APP_USER → inserted {} rows", count)
            } finally {
                ps.close()
            }
        } finally {
            parser.close()
        }
    }

    private Long readSourceFirmFromManifest(File tmpDir) {
        File manifest = new File(tmpDir, "manifest.json")
        if (!manifest.exists()) return null
        try {
            Map m = new ObjectMapper().readValue(manifest, Map.class)
            def v = m.sourceFirmId
            return v == null ? null : ((v instanceof Number) ? (v as Long) : Long.valueOf(v as String))
        } catch (Exception e) {
            log.warn("Could not read sourceFirmId from manifest: {}", e.message)
            return null
        }
    }

    private Set<String> currentColumns(java.sql.Connection conn, String table) {
        Set<String> cols = [] as Set
        conn.prepareStatement("SELECT COLUMN_NAME FROM INFORMATION_SCHEMA.COLUMNS " +
                              "WHERE TABLE_SCHEMA = 'PUBLIC' AND TABLE_NAME = ?").withCloseable { ps ->
            ps.setString(1, table)
            ps.executeQuery().withCloseable { rs ->
                while (rs.next()) cols << rs.getString(1)
            }
        }
        return cols
    }

    /**
     * Read one CSV, INSERT each row into the target table with:
     *   - ID column omitted (IDENTITY generates a fresh one, captured via generated keys)
     *   - FIRM_ID overridden to targetFirmId
     *   - FK columns remapped via `remap[referencedTable][sourceId]`
     * Populates remap[currentTable] with source_id → new_id for downstream tables.
     */
    private void importTableFromCsv(java.sql.Connection conn, File tmpDir,
                                    Map<String, Object> tableSpec, Long targetFirmId,
                                    Map<String, Map<Long, Long>> remap) {
        String table = tableSpec.name as String
        Map<String, String> fks = (Map<String, String>) tableSpec.fks
        Map<String, String> softFks = (Map<String, String>) (tableSpec.softFks ?: [:])
        File csvFile = new File(tmpDir, "${table}.csv")
        if (tableSpec.optional && !csvFile.exists()) return

        // Use commons-csv to handle quoting/escaping correctly.
        org.apache.commons.csv.CSVParser parser = org.apache.commons.csv.CSVParser.parse(
            csvFile, java.nio.charset.StandardCharsets.UTF_8,
            org.apache.commons.csv.CSVFormat.RFC4180.builder().setHeader().setSkipHeaderRecord(true).build())
        try {
            List<String> allCols = parser.headerNames.collect { it.toUpperCase() }
            int idIdx        = allCols.indexOf("ID")
            int ownerIdx     = allCols.indexOf("FIRM_ID")
            if (idIdx < 0)    throw new ValidationException("${table}.csv missing ID column")
            if (ownerIdx < 0) throw new ValidationException("${table}.csv missing FIRM_ID column")

            // Insert column list = CSV columns the table still has, EXCEPT ID (let IDENTITY assign it).
            // Table columns the CSV lacks get their DB default.
            Set<String> tableCols = currentColumns(conn, table)
            List<String> dropped = allCols.findAll { !tableCols.contains(it) }
            if (dropped) log.info("Firm import: {} no longer has column(s) {}; skipped", table, dropped)
            List<Integer> insertColIndices = (0..<allCols.size()).findAll { it != idIdx && tableCols.contains(allCols[it]) }
            List<String>  insertColNames   = insertColIndices.collect { allCols[it] }
            String colList     = insertColNames.collect { "\"${it}\"" }.join(", ")
            String placeholders = (["?"] * insertColNames.size()).join(", ")
            String insertSql   = "INSERT INTO \"PUBLIC\".\"${table}\" (${colList}) VALUES (${placeholders})"

            Map<Long, Long> myRemap = [:]
            remap[table] = myRemap

            java.sql.PreparedStatement ps = conn.prepareStatement(insertSql, ['ID'] as String[])
            try {
                for (org.apache.commons.csv.CSVRecord row : parser) {
                    Long sourceId = Long.valueOf(row.get(idIdx))
                    insertColIndices.eachWithIndex { srcIdx, dstIdx ->
                        String colName = allCols[srcIdx]
                        String rawVal = row.get(srcIdx)
                        Object bound
                        if (colName == "FIRM_ID") {
                            bound = targetFirmId
                        } else if (fks.containsKey(colName)) {
                            // FK column: remap or NULL
                            if (rawVal == null || rawVal.isEmpty()) {
                                bound = null
                            } else {
                                String refTable = fks[colName]
                                Long sourceFk = Long.valueOf(rawVal)
                                Long newFk = remap[refTable]?.get(sourceFk)
                                if (newFk == null) {
                                    throw new ValidationException(
                                        "Broken FK in ${table}: ${colName}=${sourceFk} not found in imported ${refTable}")
                                }
                                bound = newFk
                            }
                        } else if (softFks.containsKey(colName) && rawVal) {
                            // Plain id column, no DB FK: remap when the row is in the bundle, else keep.
                            bound = remap[softFks[colName]]?.get(Long.valueOf(rawVal)) ?: rawVal
                        } else if (table == 'JOURNAL_ENTRY' && colName == 'SOURCE_REF' && rawVal) {
                            bound = remapSourceRef(rawVal, remap)
                        } else {
                            // Everything else: pass string through, let JDBC coerce; empty → null.
                            bound = (rawVal == null || rawVal.isEmpty()) ? null : rawVal
                        }
                        ps.setObject(dstIdx + 1, bound)
                    }
                    ps.executeUpdate()
                    java.sql.ResultSet keys = ps.getGeneratedKeys()
                    if (keys.next()) {
                        myRemap[sourceId] = keys.getLong(1)
                    }
                    keys.close()
                }
            } finally {
                ps.close()
            }
            log.info("Firm import: {} → inserted {} rows", table, myRemap.size())
        } finally {
            parser.close()
        }
    }
}
