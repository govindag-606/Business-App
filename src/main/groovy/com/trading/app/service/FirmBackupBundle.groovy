package com.trading.app.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.trading.app.exception.ValidationException
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.time.Instant

/** The files of one firm's backup (one CSV per table, its users, attachments, manifest.json) and putting them into a firm. */
class FirmBackupBundle {

    private static final Logger log = LoggerFactory.getLogger(FirmBackupBundle.class)
    private static final List<Map<String, Object>> TENANT_TABLES = DataPortabilityTenantTables.TENANT_TABLES

    static void writeFirmManifest(File tmpDir, List<String> tables, Long sourceFirmId, String schemaVersion) {
        File manifest = new File(tmpDir, "manifest.json")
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

    // SG67 (owner-approved 2026-12-30): include DOCUMENT attachments in firm backups.
    // Lays files under attachments/<docId>/<basename> inside tmpDir so zipDirectory picks them up.
    // The subdir carries the old document id; import reads it back and remaps to the new id.
    static void copyAttachmentsForFirm(File tmpDir, long firmId, java.sql.Statement s) {
        File attachRoot = new File(tmpDir, "attachments")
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

    // SG67 restore side: after the CSV insert has committed (remap populated),
    // copy each attachments/<oldDocId>/<basename> to ./documents/restored/<newDocId>/<basename>
    // and UPDATE the inserted DOCUMENT row's STORAGE_PATH.
    static void restoreAttachmentsForFirm(File tmpDir, long targetFirmId,
                                          Map<String, Map<Long, Long>> remap, java.sql.Statement s) {
        File attachRoot = new File(tmpDir, "attachments")
        if (!attachRoot.exists() || !attachRoot.isDirectory()) return
        Map<Long, Long> docRemap = remap['DOCUMENT'] ?: [:]
        File localRoot = new File("./documents/restored")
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
            s.execute("UPDATE \"PUBLIC\".\"DOCUMENT\" SET STORAGE_PATH = '${DataPortabilityService.escape(dstFile.absolutePath)}' " +
                      "WHERE ID = ${newId} AND FIRM_ID = ${targetFirmId}")
        }
    }

    static void verifyFirmBundleTables(File tmpDir) {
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

    private static void validateCsvStructure(File csvFile, String tableName) {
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

    static void purgeFirm(java.sql.Connection conn, File tmpDir, Long targetFirmId) {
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
    static void purgeSubUsers(java.sql.Connection conn, Long targetFirmId) {
        conn.prepareStatement("DELETE FROM \"PUBLIC\".\"APP_USER\" WHERE FIRM_ID = ?").withCloseable { ps ->
            ps.setLong(1, targetFirmId)
            ps.executeUpdate()
        }
    }

    /** Logins are unique across firms, so a backup cannot go into firm B while firm A still uses the same logins. */
    static void requireFreeLogins(java.sql.Connection conn, File tmpDir, Long targetFirmId) {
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
    static void importSubUsersFromCsv(java.sql.Connection conn, File tmpDir,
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

    static Long readSourceFirmFromManifest(File tmpDir) {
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

    private static Set<String> currentColumns(java.sql.Connection conn, String table) {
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
    static void importTableFromCsv(java.sql.Connection conn, File tmpDir,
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
                            bound = DataPortabilityTenantTables.remapSourceRef(rawVal, remap)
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
