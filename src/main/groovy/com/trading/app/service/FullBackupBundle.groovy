package com.trading.app.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.trading.app.exception.ValidationException
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.security.MessageDigest
import java.time.Instant

/** The files of a full backup (schema.sql, one CSV per table, manifest.json): writing them, checking them, loading them. */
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
            s.execute("CALL CSVWRITE('${DataPortabilityService.escape(csv.absolutePath)}', 'SELECT * FROM \"PUBLIC\".\"${t}\"')")
        }
    }

    /** Runs SCRIPT TO and filters to only CREATE statements, writing schema.sql into tmpDir. */
    static File extractCreateStatements(File tmpDir, java.sql.Statement s) {
        // Export schema DDL via SCRIPT (H2 includes DROP statements which we'll remove)
        File schemaTmp = File.createTempFile("trading-schema-", ".sql")
        try {
            s.execute("SCRIPT TO '${DataPortabilityService.escape(schemaTmp.absolutePath)}'")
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

    static String computeChecksum(List<File> files) {
        // Calculate SHA256 checksum of all data files (for integrity verification)
        MessageDigest md = MessageDigest.getInstance("SHA-256")
        files.each { f -> md.update(f.readBytes()) }
        return md.digest().encodeHex().toString()
    }

    static File writeManifest(File tmpDir, List<String> tables, String checksum) {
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
        String schema = schemaFile.text
        schema.split(";").each { stmt ->
            String sql = stmt.trim()
            if (sql && sql.toUpperCase().startsWith("ALTER TABLE") == constraints) s.execute(sql)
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
                s.execute("INSERT INTO \"PUBLIC\".\"${table}\" SELECT * FROM CSVREAD('${DataPortabilityService.escape(f.absolutePath)}')")
            }
        }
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
}
