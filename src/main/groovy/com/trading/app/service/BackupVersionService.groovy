package com.trading.app.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.trading.app.exception.ValidationException
import org.flywaydb.core.Flyway
import org.flywaydb.core.api.MigrationVersion
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.sql.Connection
import java.sql.DriverManager

/**
 * Schema-version rules for restores. The Flyway migration scripts are the upgrade rules:
 * an older backup is run through them, a newer or unversioned one is refused.
 * A null Flyway (service built by hand in a test) switches the rules off.
 */
class BackupVersionService {

    private static final Logger log = LoggerFactory.getLogger(BackupVersionService.class)

    private final Flyway flyway

    BackupVersionService(Flyway flyway) {
        this.flyway = flyway
    }

    /** Full restore: call once the backup is loaded. Throws so the caller rolls back to its snapshot. */
    void upgradeRestored(java.sql.Statement s) {
        if (flyway == null) return
        String history = flyway.configuration.table
        boolean hasHistory = column(s, "SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA = 'PUBLIC'")
            .contains(history)
        List<String> versions = hasHistory ?
            column(s, "SELECT \"version\" FROM \"PUBLIC\".\"${history}\" WHERE \"success\" AND \"version\" IS NOT NULL") : []
        check(versions.collect { MigrationVersion.fromVersion(it) }.max())
        flyway.migrate()
    }

    /**
     * Firm restore: if the extracted bundle is older than the app, rewrite its CSVs at the current schema.
     * The bundle goes into a throwaway in-memory DB built at its version, which is then migrated.
     * Changes nothing in the live DB. A migration sees only this firm's rows here (no app_user rows).
     */
    void upgradeFirmBundle(File dir, List<String> tenantTables) {
        File manifest = new File(dir, "manifest.json")
        if (flyway == null || !manifest.exists()) return   // a missing manifest is refused by the bundle check
        Object raw = new ObjectMapper().readValue(manifest, Map.class).schemaVersion
        MigrationVersion version = null
        if (raw != null) {
            if (!(raw.toString() ==~ /\d+(\.\d+)*/)) throw new ValidationException("Invalid schema version in backup")
            version = MigrationVersion.fromVersion(raw.toString())
        }
        if (check(version) == 0) return

        String url = "jdbc:h2:mem:upgrade-${UUID.randomUUID()}"
        // The in-memory DB lives as long as this connection.
        DriverManager.getConnection(url, "sa", "").withCloseable { Connection conn ->
            migrateTemp(url, version.version)
            Set<String> oldTables = tables(conn)
            load(conn, dir, oldTables)
            migrateTemp(url, null)
            Set<String> newTables = tables(conn)
            conn.createStatement().withCloseable { s ->
                tenantTables.findAll { newTables.contains(it) }.each { t ->
                    File csv = new File(dir, "${t}.csv")
                    // Keep "the bundle lacks this table" as it was, unless the table is new or a migration filled it.
                    boolean write = csv.exists() || !oldTables.contains(t) ||
                        !column(s, "SELECT ID FROM \"PUBLIC\".\"${t}\" LIMIT 1").isEmpty()
                    if (write) s.execute("CALL CSVWRITE('${quote(csv)}', 'SELECT * FROM \"PUBLIC\".\"${t}\"')")
                }
            }
        }
        log.info("Firm backup upgraded from schema version {}", version.version)
    }

    /** @return below 0 when the backup is older than the app, 0 when equal. */
    private int check(MigrationVersion backup) {
        if (backup == null) {
            throw new ValidationException(
                "Backup has no schema version; only backups taken by this app version or later can be restored")
        }
        // Resolved only: info() also lists versions that are just in the loaded DB's history.
        // Real V scripts only: the "<< Flyway Baseline >>" marker (version 0) also reports state.resolved.
        List<MigrationVersion> known = flyway.info().all()
            .findAll { it.state.resolved && it.version && !it.type.synthetic && !it.type.baseline }*.version
        int order = backup <=> known.max()
        if (order > 0) {
            throw new ValidationException("Backup is from a newer app version (v${backup.version}); update the app first")
        }
        // Only a version this app has a script for: a hand-made "0" would build an empty schema and wipe the firm.
        if (!known.contains(backup)) {
            throw new ValidationException("Backup has an unknown schema version (v${backup.version})")
        }
        return order
    }

    private void migrateTemp(String url, String target) {
        // Same class loader as the app's Flyway, so classpath:db/migration resolves on a request thread too.
        def config = Flyway.configure(flyway.configuration.classLoader).dataSource(url, "sa", "")
            .locations(flyway.configuration.locations)
        if (target) config.target(target)
        config.load().migrate()
    }

    private void load(Connection conn, File dir, Set<String> tables) {
        conn.createStatement().withCloseable { it.execute("SET REFERENTIAL_INTEGRITY FALSE") }   // any load order
        dir.listFiles()?.findAll { it.name.endsWith(".csv") }?.each { File csv ->
            String table = csv.name - ".csv"
            if (!tables.contains(table)) return   // also keeps an untrusted file name out of the SQL
            org.apache.commons.csv.CSVParser.parse(csv, java.nio.charset.StandardCharsets.UTF_8,
                    org.apache.commons.csv.CSVFormat.RFC4180.builder().setHeader().setSkipHeaderRecord(true).build())
                .withCloseable { parser -> insert(conn, table, parser) }
        }
        conn.createStatement().withCloseable { it.execute("SET REFERENTIAL_INTEGRITY TRUE") }
    }

    private void insert(Connection conn, String table, org.apache.commons.csv.CSVParser parser) {
        List<String> header = parser.headerNames.collect { it.toUpperCase() }
        Set<String> known = [] as Set
        conn.metaData.getColumns(null, "PUBLIC", table, null).withCloseable { rs ->
            while (rs.next()) known << rs.getString("COLUMN_NAME")
        }
        List<Integer> used = (0..<header.size()).findAll { known.contains(header[it]) }
        String sql = "INSERT INTO \"PUBLIC\".\"${table}\" (${used.collect { "\"${header[it]}\"" }.join(', ')}) " +
                     "VALUES (${used.collect { '?' }.join(', ')})"
        conn.prepareStatement(sql).withCloseable { ps ->
            for (org.apache.commons.csv.CSVRecord row : parser) {
                used.eachWithIndex { src, i -> ps.setObject(i + 1, row.get(src) ?: null) }
                ps.executeUpdate()
            }
        }
        // Rows were inserted with their old IDs; a migration that adds rows must not collide with them.
        conn.createStatement().withCloseable { s ->
            long next = column(s, "SELECT COALESCE(MAX(ID), 0) + 1 FROM \"PUBLIC\".\"${table}\"")[0] as long
            s.execute("ALTER TABLE \"PUBLIC\".\"${table}\" ALTER COLUMN ID RESTART WITH ${next}")
        }
    }

    private Set<String> tables(Connection conn) {
        conn.createStatement().withCloseable { s ->
            column(s, "SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA = 'PUBLIC'") as Set
        }
    }

    private static List<String> column(java.sql.Statement s, String sql) {
        List<String> out = []
        s.executeQuery(sql).withCloseable { rs ->
            while (rs.next()) out << rs.getString(1)
        }
        return out
    }

    private static String quote(File f) {
        f.absolutePath.replace("'", "''")
    }
}
