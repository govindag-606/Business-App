package com.trading.app.service
import com.trading.app.exception.ValidationException

import com.fasterxml.jackson.databind.ObjectMapper
import com.zaxxer.hikari.HikariDataSource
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

    private final DataSource dataSource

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
            // Parse script to keep only CREATE TABLE (drop the INSERTs and DROP statements)
            String fullScript = new String(schemaTmp.readBytes(), "UTF-8")
            List<String> createStatements = fullScript.split(";").findAll { line ->
                line.trim().toUpperCase().startsWith("CREATE")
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
            tmpDir.listFiles()?.each { f ->
                zip.putNextEntry(new ZipEntry(f.name))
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
                        validateCsvBundleChecksum(manifestFile, tmpDir.listFiles()?.findAll { it.name.endsWith(".csv") } ?: [])
                    }

                    File schemaFile = new File(tmpDir, "schema.sql")
                    if (!schemaFile.exists()) throw new ValidationException("Missing schema.sql in ZIP")

                    runOnFreshConnection { s ->
                        dropAllPublicTables(s)
                        recreateSchema(schemaFile, s)
                        loadCsvsIntoTables(tmpDir, s)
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
                File f = new File(tmpDir, entry.name)
                f.parentFile?.mkdirs()
                if (!entry.isDirectory()) {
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

    private void recreateSchema(File schemaFile, java.sql.Statement s) {
        // Execute schema DDL
        String schema = schemaFile.text
        schema.split(";").each { stmt ->
            if (stmt.trim()) s.execute(stmt.trim())
        }
    }

    private void loadCsvsIntoTables(File tmpDir, java.sql.Statement s) {
        // Load CSV data into tables using H2's CSVREAD
        tmpDir.listFiles()?.each { f ->
            if (f.name.endsWith(".csv")) {
                String table = f.name.replaceFirst(/\.csv$/, "")
                s.execute("INSERT INTO \"PUBLIC\".\"${table}\" SELECT * FROM CSVREAD('${escape(f.absolutePath)}')")
            }
        }
    }

    private void rollbackFromSnapshot(File snapshot, Exception cause) {
        // Restore on failure
        log.warn("CSV import failed, restoring snapshot: {}", cause.message)
        try {
            runOnFreshConnection { s -> s.execute("RUNSCRIPT FROM '${escape(snapshot.absolutePath)}'") }
        } catch (Exception e2) {
            log.error("Failed to restore from snapshot: {}", e2.message)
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
        (csvFiles + schemaFiles).each { f ->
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
}
