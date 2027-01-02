package com.trading.app.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.trading.app.exception.ValidationException
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.security.MessageDigest
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The files of a full backup (schema.sql, one CSV per table, attached files, manifest.json): writing them, checking them, loading them. */
class FullBackupBundle {

    private static final Logger log = LoggerFactory.getLogger(FullBackupBundle.class)

    static List<String> listPublicTables(java.sql.Statement s) {
        List<String> tables = []
        s.executeQuery("""SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES
                          WHERE TABLE_SCHEMA = 'PUBLIC' AND TABLE_TYPE = 'BASE TABLE'
                          ORDER BY TABLE_NAME""").withCloseable { rs ->
            while (rs.next()) tables << rs.getString(1)
        }
        return tables
    }

    static void dumpTablesToCsv(List<String> tables, File tmpDir, java.sql.Statement s) {
        tables.each { t ->
            File csv = new File(tmpDir, "${t}.csv")
            s.execute("CALL CSVWRITE('${DataPortabilityService.escape(csv.absolutePath)}', 'SELECT * FROM \"PUBLIC\".\"${t}\"', 'charset=UTF-8')")
        }
    }

    /** Writes schema.sql: CREATE and ALTER TABLE (primary/unique/foreign keys), no data. */
    static File extractCreateStatements(File tmpDir, java.sql.Statement s) {
        List<String> statements = []
        s.executeQuery("SCRIPT NODATA").withCloseable { rs ->      // one row per statement
            while (rs.next()) {
                String stmt = rs.getString(1).trim(), start = stmt.toUpperCase()
                if (start.startsWith("CREATE") || start.startsWith("ALTER TABLE")) statements << stmt
            }
        }
        File schema = new File(tmpDir, "schema.sql")
        schema.setText(statements.join("\n"), "UTF-8")
        return schema
    }

    /** Splits at each ";" that is not inside quotes. */
    static List<String> splitStatements(String script) {
        List<String> out = []
        StringBuilder now = new StringBuilder()
        String quote = null
        script.each { String c ->
            if (quote == null && c == ';') {
                out << now.toString()
                now.setLength(0)
                return
            }
            if (c == quote) quote = null
            else if (quote == null && (c == "'" || c == '"')) quote = c
            now << c
        }
        return (out << now.toString())*.trim().findAll { it }
    }

    static String computeChecksum(List<File> files) {
        // Calculate SHA256 checksum of all data files (for integrity verification)
        MessageDigest md = MessageDigest.getInstance("SHA-256")
        files.each { f -> md.update(f.readBytes()) }
        return md.digest().encodeHex().toString()
    }

    static File writeManifest(File tmpDir, List<String> tables, String checksum) {
        File manifest = new File(tmpDir, "manifest.json")
        manifest.setText("""{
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
""", "UTF-8")
        return manifest
    }

    static void dropAllPublicTables(java.sql.Statement s) {
        // Drop existing tables before recreating schema (CASCADE to handle FK dependencies)
        s.executeQuery("SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA = 'PUBLIC' AND TABLE_TYPE = 'BASE TABLE'").withCloseable { rs ->
            List<String> tables = []
            while (rs.next()) tables << rs.getString(1)
            tables.each { t -> s.execute("DROP TABLE IF EXISTS \"PUBLIC\".\"${t}\" CASCADE") }
        }
    }

    static void recreateSchema(File schemaFile, java.sql.Statement s, boolean constraints = false) {
        // Execute schema DDL: the ALTER TABLE statements when constraints, everything else otherwise
        splitStatements(schemaFile.getText("UTF-8")).each { String sql ->
            if (sql.toUpperCase().startsWith("ALTER TABLE") == constraints) s.execute(sql)
        }
    }

    static void loadCsvsIntoTables(File tmpDir, java.sql.Statement s) {
        // Load CSV data into tables using H2's CSVREAD
        List<String> tables = listPublicTables(s)
        tmpDir.listFiles()?.each { f ->
            if (f.name.endsWith(".csv")) {
                String table = f.name.replaceFirst(/\.csv$/, "")
                // The file name is untrusted and goes into the SQL: it must be a real table.
                if (!tables.contains(table)) throw new ValidationException("Unknown table in backup: ${f.name}")
                s.execute("INSERT INTO \"PUBLIC\".\"${table}\" SELECT * FROM CSVREAD('${DataPortabilityService.escape(f.absolutePath)}', NULL, 'charset=UTF-8')")
            }
        }
    }

    /** Empty database in, the backup's tables and rows out. */
    static void load(File tmpDir, java.sql.Statement s) {
        File schemaFile = new File(tmpDir, "schema.sql")
        recreateSchema(schemaFile, s)
        loadCsvsIntoTables(tmpDir, s)
        recreateSchema(schemaFile, s, true)   // constraints last: CSVs load in no FK order
    }

    static void validateCsvBundleChecksum(File manifestFile, List<File> csvFiles) {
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

    /** Validate CSV bundle (.zip) before import. Checks for required files. */
    static void validateCsvBundle(byte[] zipData) {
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

    // Writes the bundle to a temp ZIP file on disk, streaming each file through rather than holding it
    // (or the whole ZIP) in memory — so a backup of many/large attached files does not exhaust the heap
    // (NEW39). The caller owns the returned file and must delete it after use.
    static File zipDirectoryToFile(File tmpDir) {
        File zipFile = File.createTempFile("trading-backup-", ".zip")
        new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(zipFile))).withCloseable { zip ->
            java.nio.file.Path root = tmpDir.toPath()
            tmpDir.eachFileRecurse(groovy.io.FileType.FILES) { f ->
                String name = root.relativize(f.toPath()).toString().replace(File.separatorChar, (char) '/')
                zip.putNextEntry(new ZipEntry(name))
                f.withInputStream { ins -> ins.transferTo(zip) }
                zip.closeEntry()
            }
        }
        return zipFile
    }

    static void extractZipTo(byte[] zipData, File tmpDir) {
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
}
