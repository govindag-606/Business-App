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

    /** Since this version a firm is a row of its own and the logins belong to it; before, the firm was its owner's login. */
    private static final MigrationVersion FIRM_TABLE = MigrationVersion.fromVersion("10")
    private static final List<String> LOGIN_TABLES = ['APP_USER', 'USER_CAPABILITY', 'PERMISSION_AUDIT']

    private final Flyway flyway

    BackupVersionService(Flyway flyway) {
        this.flyway = flyway
    }

    /** Full restore: call once the backup is loaded. Throws so the caller rolls back to its snapshot. */
    void upgradeRestored(java.sql.Statement s) {
        if (flyway == null) return
        if (checkRestored(s) < FIRM_TABLE) addFirms(s)
        flyway.migrate()
    }

    /** The version of a loaded full backup; throws when this app cannot restore it. */
    MigrationVersion checkRestored(java.sql.Statement s) {
        if (flyway == null) return null
        String history = flyway.configuration.table
        boolean hasHistory = column(s, "SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA = 'PUBLIC'")
            .contains(history)
        List<String> versions = hasHistory ?
            column(s, "SELECT \"version\" FROM \"PUBLIC\".\"${history}\" WHERE \"success\" AND \"version\" IS NOT NULL") : []
        MigrationVersion version = versions.collect { MigrationVersion.fromVersion(it) }.max()
        check(version)
        return version
    }

    /**
     * Firm restore: if the extracted bundle is older than the app, rewrite its CSVs at the current schema.
     * The bundle goes into a throwaway in-memory DB built at its version, which is then migrated.
     * Changes nothing in the live DB. A migration sees only this firm's rows here, and of app_user nothing but a stand-in owner for versions before V10.
     * A bundle from before the firm table lacks the owner's login, so it restores the books only: the firm keeps its logins and their rights.
     */
    void upgradeFirmBundle(File dir, List<String> tenantTables) {
        File manifest = new File(dir, "manifest.json")
        if (flyway == null || !manifest.exists()) return   // a missing manifest is refused by the bundle check
        Map about = new ObjectMapper().readValue(manifest, Map.class)
        Object raw = about.schemaVersion
        MigrationVersion version = null
        if (raw != null) {
            if (!(raw.toString() ==~ /\d+(\.\d+)*/)) throw new ValidationException("Invalid schema version in backup")
            version = MigrationVersion.fromVersion(raw.toString())
        }
        if (check(version) == 0) return
        boolean loginsStay = version < FIRM_TABLE
        if (loginsStay) LOGIN_TABLES.each { new File(dir, "${it}.csv").delete() }

        String url = "jdbc:h2:mem:upgrade-${UUID.randomUUID()}"
        // The in-memory DB lives as long as this connection.
        DriverManager.getConnection(url, "sa", "").withCloseable { Connection conn ->
            migrateTemp(url, version.version)
            Set<String> oldTables = tables(conn)
            load(conn, dir, oldTables)
            if (loginsStay) addOwner(conn, about.sourceOwnerUserId)
            migrateTemp(url, null)
            Set<String> newTables = tables(conn)
            conn.createStatement().withCloseable { s ->
                tenantTables.findAll { newTables.contains(it) && !(loginsStay && LOGIN_TABLES.contains(it)) }.each { t ->
                    File csv = new File(dir, "${t}.csv")
                    // Keep "the bundle lacks this table" as it was, unless the table is new or a migration filled it.
                    boolean write = csv.exists() || !oldTables.contains(t) ||
                        !column(s, "SELECT ID FROM \"PUBLIC\".\"${t}\" LIMIT 1").isEmpty()
                    if (write) s.execute("CALL CSVWRITE('${quote(csv)}', 'SELECT * FROM \"PUBLIC\".\"${t}\"', 'charset=UTF-8')")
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

    private static void addOwner(Connection conn, Object id) {
        if (!(id instanceof Number)) throw new ValidationException("The backup does not say which firm it belongs to")
        conn.prepareStatement("INSERT INTO app_user (id, username, password_hash, role) VALUES (?, 'owner', '-', 'FIRM_ADMIN')").withCloseable { ps ->
            ps.setLong(1, id as long)
            ps.executeUpdate()
        }
        conn.createStatement().withCloseable { addFirms(it) }
    }

    // V10 links every row to a firm but creates none: it was written for an empty database. Its "if not exists" finds what is added here.
    // Until then a firm was its owner's login, and staff pointed at that login (since V8), so the firm takes the owner's number.
    private static void addFirms(java.sql.Statement s) {
        boolean staff = column(s, "SELECT COLUMN_NAME FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = 'PUBLIC' AND TABLE_NAME = 'APP_USER'").contains('PARENT_FIRM_USER_ID')
        // The admin's own backup schedule (and the party saved with it) has no firm, which V10 refuses.
        ['firm_settings', 'party'].each { s.execute("DELETE FROM ${it} WHERE owner_user_id = -1") }
        s.execute("CREATE TABLE firm (id bigint generated by default as identity, name varchar(200) not null, date_created timestamp(6) not null, " +
                  "last_updated timestamp(6) not null, deleted_at timestamp(6), version bigint default 0, primary key (id))")
        s.execute("ALTER TABLE app_user ADD COLUMN firm_id bigint")
        s.execute("UPDATE app_user SET firm_id = ${staff ? 'COALESCE(parent_firm_user_id, id)' : 'id'} WHERE role <> 'ADMIN'")
        s.execute("INSERT INTO firm (id, name, date_created, last_updated, deleted_at) SELECT id, COALESCE(NULLIF(TRIM(firm_name), ''), username), " +
                  "COALESCE(date_created, LOCALTIMESTAMP), LOCALTIMESTAMP, deleted_at FROM app_user WHERE firm_id = id")
        restartIds(s, 'FIRM')
    }

    // Rows were inserted with their old IDs; the next new row must not collide with them.
    private static void restartIds(java.sql.Statement s, String table) {
        long next = column(s, "SELECT COALESCE(MAX(ID), 0) + 1 FROM \"PUBLIC\".\"${table}\"")[0] as long
        s.execute("ALTER TABLE \"PUBLIC\".\"${table}\" ALTER COLUMN ID RESTART WITH ${next}")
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
        conn.createStatement().withCloseable { restartIds(it, table) }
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
