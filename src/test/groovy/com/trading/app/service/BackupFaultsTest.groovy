package com.trading.app.service

import com.trading.app.dryrun.DryRun
import com.trading.app.dryrun.PathCases
import com.trading.app.exception.ValidationException
import com.trading.app.security.TenantContext
import org.h2.jdbcx.JdbcDataSource
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.config.AutowireCapableBeanFactory
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mock.web.MockMultipartFile
import org.springframework.security.core.context.SecurityContextHolder

import javax.sql.DataSource
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.Statement
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

import static org.junit.jupiter.api.Assertions.*
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart

/** Backup and restore when something is unusual: odd text, staff managed by the admin, files, a damaged or edited backup. */
@SpringBootTest(properties = ['spring.datasource.url=jdbc:h2:mem:backupfaults;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE', 'spring.jpa.hibernate.ddl-auto=validate',
                              'spring.flyway.enabled=true', 'spring.flyway.baseline-on-migrate=true', 'spring.flyway.baseline-version=0'])
@AutoConfigureMockMvc(addFilters = false, print = MockMvcPrint.NONE)
class BackupFaultsTest {

    @Autowired AutowireCapableBeanFactory beans
    @Autowired JdbcTemplate jdbc
    @Autowired DataSource dataSource
    @Autowired DataPortabilityService backup
    @Autowired DocumentService documents
    @TempDir File temp

    static final String SECRET = 'hash-of-a-password'
    DryRun app
    Set<String> written = []

    @BeforeEach
    void start() {
        app = new DryRun().tap { beans.autowireBean(it) }
        app.unlockAdmin()
        // never the number of a login, and document folders no real one uses
        if (jdbc.queryForObject('SELECT COUNT(*) FROM FIRM', Long) == 0) {
            jdbc.execute('ALTER TABLE FIRM ALTER COLUMN ID RESTART WITH 1000')
            jdbc.execute('ALTER TABLE DOCUMENT ALTER COLUMN ID RESTART WITH 900000000')
        }
        app.newFirm()
    }

    @AfterEach
    void tidy() {
        noteFiles()
        jdbc.update('DELETE FROM DOCUMENT')
        File own = new File('documents').canonicalFile
        written.collect { new File(it).canonicalFile }.findAll { it.toPath().startsWith(own.toPath()) }.each { f ->
            f.delete()
            for (File dir = f.parentFile; dir.toPath().startsWith(own.toPath()) && dir.delete(); dir = dir.parentFile) { }
        }
        TenantContext.clear()
        SecurityContextHolder.clearContext()
    }

    @Test
    void fullBackupKeepsTextWithASemicolon() {
        PathCases.busyFirm(app)
        app.ok app.expense('RENT', 10, description: 'Goods not taken back; create a new bill for exchange')
        app.ok app.expense('RENT', 10, description: "It's ₹5; ALTER TABLE \"x\"; चावल")
        Map before = app.picture(true), rows = app.rows()
        byte[] zip = backup.exportCsvBundle()
        app.ok app.expense('RENT', 99)

        sameBooks(restoreAll(zip), before)
        assertEquals(rows, app.rows())
        app.ok app.expense('RENT', 1), 'a new entry after the restore'
        booksAreRight()
    }

    @Test
    void firmBackupRestoresAfterTheAdminManagedItsStaff() {
        PathCases.busyFirm(app)
        String staff = "staff${System.nanoTime()}"
        Long admin = app.users.findByUsername('admin').get().id
        asAdmin { app.ok app.send("/admin/firms/${app.firm}/users", [username: staff, password: 'dry-run-1', role: 'FIRM_VIEWER', capabilities: 'CAN_EXPORT']) }
        Map before = app.picture(true)
        List<Long> audit = changedBy()
        assertTrue(audit && audit.every { it == admin }, 'the admin must be in the staff history')
        byte[] zip = backup.exportFirmCsvBundle(app.firm)
        app.ok app.expense('RENT', 99)

        sameBooks(restoreFirm(zip), before)
        assertEquals(audit, changedBy())
        // a firm with the admin's number: the history must still not end up at some other login
        sameBooks(restoreFirm(rewrite(zip) { name, raw -> name == 'manifest.json' ? text(raw).replaceFirst(/"sourceFirmId": \d+/, "\"sourceFirmId\": ${admin}").bytes : raw }), before)
        assertEquals(audit, changedBy())
        booksAreRight()
    }

    @Test
    void adminCanSwitchOnTheAutomaticBackup() {
        PathCases.busyFirm(app)
        app.ok app.send('/settings', [firmName: 'Own settings', ownerName: 'Ramesh', overdueThresholdDays: 30])
        Map before = app.picture(true)
        asAdmin {
            app.ok app.send('/admin/schedule', [backupFrequency: 'DAILY', backupRetentionCount: 3, backupDirectory: temp.absolutePath])
            app.ok app.send('/admin/backup-now')
        }
        assertEquals([1L], [jdbc.queryForObject("SELECT COUNT(*) FROM FIRM_SETTINGS WHERE FIRM_ID = -1 AND BACKUP_FREQUENCY = 'DAILY'", Long)])
        assertEquals(0L, jdbc.queryForObject('SELECT COUNT(*) FROM PARTY WHERE FIRM_ID = -1', Long))
        File all = new File(temp, 'all-firms').listFiles()[0], one = new File(temp, "firm-${app.firm}").listFiles()[0]

        sameBooks(restoreAll(all.bytes), before)
        assertEquals(1L, settingsOf(-1L), 'the schedule is part of the full backup')
        sameBooks(restoreFirm(one.bytes), before)
        assertEquals([1L, 1L], [settingsOf(-1L), settingsOf(app.firm)])
        booksAreRight()
        asAdmin { app.ok app.send("/admin/firms/${app.firm}/delete") }
        assertEquals([1L, 0L], [settingsOf(-1L), settingsOf(app.firm)])
    }

    @Test
    void firmBackupCannotBringInAGlobalAdmin() {
        byte[] zip = rewrite(backup.exportFirmCsvBundle(app.firm)) { name, raw ->
            name == 'APP_USER.csv' ? text(raw).replace('"FIRM_ADMIN"', '"ADMIN"').getBytes('UTF-8') : raw
        }
        Map before = app.rows()
        Map r = restoreFirm(zip)
        assertFalse(r.ok)
        assertTrue(r.msg.contains('role'), r.msg)
        assertEquals(before, app.rows())
        assertEquals(1L, jdbc.queryForObject("SELECT COUNT(*) FROM APP_USER WHERE ROLE = 'ADMIN'", Long))
    }

    @Test
    void aFilePathInABackupCannotLeaveTheDocumentsFolder() {
        attachBill()
        File secret = new File(temp, 'secret.txt').tap { text = 'SECRET' }
        byte[] zip = rewrite(backup.exportFirmCsvBundle(app.firm)) { name, raw ->
            name == 'DOCUMENT.csv' ? text(raw).replaceFirst(/"[^"]*documents\/[^"]*"/, "\"${secret.absolutePath}\"").getBytes('UTF-8') : name.startsWith('attachments/') ? null : raw
        }
        Map r = restoreFirm(zip)
        assertTrue(r.ok, r.msg)
        assertFalse(pathOf().contains('secret.txt') && !new File(pathOf()).canonicalPath.startsWith(new File('documents').canonicalPath), pathOf())
        assertThrows(Exception) { documents.downloadDocument(docOf()) }

        // the same path already in the database
        jdbc.update('UPDATE DOCUMENT SET STORAGE_PATH = ? WHERE FIRM_ID = ?', secret.absolutePath, app.firm)
        assertThrows(Exception) { documents.downloadDocument(docOf()) }
        assertFalse(entries(backup.exportFirmCsvBundle(app.firm)).keySet().any { it.endsWith('secret.txt') })
        assertFalse(entries(backup.exportCsvBundle()).keySet().any { it.endsWith('secret.txt') })
        documents.deleteDocument(docOf())
        assertTrue(secret.exists())
        assertEquals([], jdbc.queryForList('SELECT ID FROM DOCUMENT WHERE FIRM_ID = ?', Long, app.firm))
    }

    @Test
    void fullBackupBringsBackTheAttachedFiles() {
        attachBill()
        Map before = app.picture(true)
        byte[] zip = backup.exportCsvBundle()
        assertTrue(new File(pathOf()).delete())
        Map r = restoreAll(zip)
        sameBooks(r, before)
        assertNull(r.warning)
        assertEquals('THE BILL', text(documents.downloadDocument(docOf())))

        // made at version 14, before the files were part of it
        assertTrue(new File(pathOf()).delete())
        r = restoreAll(rewrite(zip) { name, raw ->
            name.startsWith('attachments/') ? null : asVersion14(name, raw)
        })
        sameBooks(r, before)
        assertEquals(1L, jdbc.queryForObject("SELECT COUNT(*) FROM \"flyway_schema_history\" WHERE \"version\" = '15'", Long))
        assertTrue((r.warning ?: '').contains('1 attached file'), "warning: ${r.warning}")
    }

    /** Statement lines of before version 16 named a bill and a payment; restored, they belong to the bank account and name the voucher. */
    @Test
    void anOlderFullBackupBringsItsStatementLines() {
        app.ok app.sell(app.ok(app.party('Buyer', 'BUYER')), app.ok(app.product('Rice', 0, 100, 50)), 1, 80, paid: 5, from: app.bank)
        def paid = jdbc.queryForMap('SELECT ID, TRANSACTION_ID, ACCOUNT_ID, FIRM_ID FROM PAYMENT_HISTORY WHERE ACCOUNT_ID = ?', app.bank)
        Map r = restoreAll(rewrite(backup.exportCsvBundle()) { name, raw -> asVersion14(name, raw, "\"5.00\",\"2026-12-01\",,\"1\",\"${paid.FIRM_ID}\",,,\"SYSTEM\",\"MATCHED\",\"${paid.TRANSACTION_ID}\",\"${paid.ID}\"") })
        assertTrue(r.ok, r.msg)
        def line = jdbc.queryForMap('SELECT ACCOUNT_ID, MATCHED_REF, STATUS FROM TRANSACTION_RECONCILIATION')
        assertEquals([paid.ACCOUNT_ID, 'MATCHED'], [line.ACCOUNT_ID, line.STATUS])
        assertTrue(line.MATCHED_REF in ["transaction:${paid.TRANSACTION_ID}", "payment:${paid.ID}"]*.toString(), line.MATCHED_REF)
    }

    @Test
    void oneFileThatCannotBeReadDoesNotStopTheBackup() {
        attachBill()
        File locked = new File(pathOf())
        assertTrue(locked.setReadable(false))
        org.junit.jupiter.api.Assumptions.assumeFalse(locked.canRead(), 'root reads everything')
        try {
            // one that is asked for by hand says so; the automatic one goes on, tells it, and keeps the older backups
            [{ backup.exportCsvBundle() }, { backup.exportFirmCsvBundle(app.firm) }].each { byHand ->
                assertTrue(assertThrows(ValidationException, byHand as org.junit.jupiter.api.function.Executable).message.contains(locked.name))
            }
            File all = new File(temp, 'all-firms').tap { mkdirs() }
            ['20200101-000000', '20200102-000000'].each { new File(all, "auto-backup-${it}.zip").text = 'older' }
            asAdmin {
                app.ok app.send('/admin/schedule', [backupFrequency: 'DAILY', backupRetentionCount: 1, backupDirectory: temp.absolutePath])
                Map r = app.send('/admin/backup-now'); app.ok r
                assertTrue((r.warning ?: '').contains("document ${docOf()}"), "warning: ${r}")
            }
            assertEquals(3, all.listFiles().length, 'older backups are kept')
            byte[] zip = all.listFiles().max { it.name }.bytes
            assertTrue(entries(zip).containsKey('DOCUMENT.csv'))
            assertFalse(entries(zip).keySet().any { it.startsWith('attachments/') })
            locked.setReadable(true)
            asAdmin { Map r = app.send('/admin/backup-now'); app.ok r; assertNull(r.warning) }
            assertEquals(1, all.listFiles().length, 'pruned again')
            // the same fault with no space left is not one bad file: no backup may look complete
            locked.setReadable(false)
            File full = new File(temp, 'full') { @Override long getUsableSpace() { 0L } }
            dataSource.connection.withCloseable { c -> c.createStatement().withCloseable { s ->
                assertThrows(IllegalStateException) { BackupAttachments.copyInto(full, null, s, []) }
            } }
        } finally { locked.setReadable(true) }
    }

    @Test
    void aRestoredFirmDoesNotTakeTheFileOfAnotherFirm() {
        attachBill()
        String theirs = pathOf()
        byte[] zip = rewrite(backup.exportFirmCsvBundle(app.firm)) { name, raw ->
            name.startsWith('attachments/') ? null : name in ['APP_USER.csv', 'USER_CAPABILITY.csv', 'PERMISSION_AUDIT.csv'] ? text(raw).readLines()[0].bytes : raw
        }
        app.newFirm()
        Map r = restoreFirm(zip)
        assertTrue(r.ok, r.msg)
        assertTrue((r.warning ?: '').contains('1 attached file'), "warning: ${r.warning}")
        assertNotEquals(theirs, pathOf())
        documents.deleteDocument(docOf())
        assertTrue(new File(theirs).exists())
    }

    @Test
    void aMissingAttachedFileIsToldAfterAFirmRestore() {
        attachBill()
        byte[] zip = backup.exportFirmCsvBundle(app.firm)
        Map r = restoreFirm(zip)
        assertTrue(r.ok, r.msg)
        assertNull(r.warning)
        assertEquals('THE BILL', text(documents.downloadDocument(docOf())))
        assertFalse(app.page('/backup').text.contains('no longer on this computer'), 'told although the file is there')
        r = restoreFirm(rewrite(zip) { name, raw -> name.startsWith('attachments/') ? null : name == 'DOCUMENT.csv' ? text(raw).replace('/transactions/', '/gone/').getBytes('UTF-8') : raw })
        assertTrue(r.ok, r.msg)
        assertTrue((r.warning ?: '').contains('1 attached file'), "warning: ${r.warning}")
        assertTrue(app.page('/backup').text.contains('no longer on this computer: <strong>1</strong>'), 'the backup page does not tell it')
    }

    @Test
    void aDamagedBackupNeverTouchesTheDatabase() {
        byte[] zip = backup.exportCsvBundle()
        List<String> sql = []
        def service = new DataPortabilityService(spying(dataSource) { sql << it }).tap { it.flyway = backup.flyway }
        [changed      : rewrite(zip) { name, raw -> name == 'PARTY.csv' ? (text(raw) + '\n').bytes : raw },
         'not a zip'  : 'hello'.bytes,
         'cut short'  : java.util.Arrays.copyOf(zip, zip.length.intdiv(2)),
         'no schema'  : rewrite(zip) { name, raw -> name == 'schema.sql' ? null : raw },
         'bad schema' : rewrite(zip) { name, raw -> name == 'schema.sql' ? 'CREATE NONSENSE;'.bytes : name == 'manifest.json' ? text(raw).replaceFirst(/sha256:\w+/, '').bytes : raw },
         'newer app'  : rewrite(zip) { name, raw -> name == 'flyway_schema_history.csv' ? text(raw).replaceFirst(/"\d+","15"/, '"98","999"').bytes : name == 'manifest.json' ? text(raw).replaceFirst(/sha256:\w+/, '').bytes : raw }
        ].each { String what, byte[] bad ->
            sql.clear()
            assertThrows(Exception, { service.importCsvBundle(bad) }, what)
            assertEquals([], sql.findAll { it.startsWith('DROP') || it.startsWith('RUNSCRIPT') }, what)
        }
    }

    @Test
    void theSafetyCopyStaysWhenTheRollbackFails() {
        DataSource db = smallDb()
        byte[] zip = new DataPortabilityService(db).exportCsvBundle()
        List<String> broken = ['INSERT INTO']
        def service = new DataPortabilityService(spying(db) { sql -> if (broken.any { sql.startsWith(it) }) throw new java.sql.SQLException("disk full; SQL statement: ${SECRET}") })
        def copies = { (temp.listFiles() ?: []).findAll { it.name.endsWith('.sql') } }

        [service].each { it.safetyFolder = temp }
        assertNull(DataPortabilityService.unfinishedRestore(temp))
        assertThrows(Exception) { service.importCsvBundle(zip) }
        assertEquals(1L, new JdbcTemplate(db).queryForObject('SELECT COUNT(*) FROM PARTY', Long), 'rolled back')
        assertEquals([], copies())
        def noMemory = new DataPortabilityService(spying(db) { sql -> if (sql.startsWith('INSERT INTO')) throw new OutOfMemoryError('Java heap space') }).tap { it.safetyFolder = temp }
        assertThrows(Exception) { noMemory.importCsvBundle(zip) }
        assertEquals(1L, new JdbcTemplate(db).queryForObject('SELECT COUNT(*) FROM PARTY', Long), 'rolled back when the memory ran out')
        assertEquals([], copies())

        broken << 'RUNSCRIPT'
        def e = assertThrows(com.trading.app.exception.RestoreFailedException) { service.importCsvBundle(zip) }
        assertTrue(new com.trading.app.controller.GlobalExceptionHandler().handleRestoreFailed(e).body.contains('before-restore-'), 'told without reading the database')
        assertTrue(DataPortabilityService.unfinishedRestore(temp).contains(copies()[0].absolutePath), 'told at the next start')
        assertEquals(1, copies().size())
        assertTrue(e.message.contains(copies()[0].absolutePath), e.message)
        for (Throwable t = e; t != null; t = t.cause) assertFalse((t.message ?: '').contains(SECRET), 'the values of a row must not reach the screen or the log')
        assertTrue(copies()[0].getText('UTF-8').contains('INSERT INTO'))
    }

    @Test
    void aBillSavedDuringTheBackupDoesNotBreakIt() {
        DataSource db = smallDb()
        boolean saved = false
        def service = new DataPortabilityService(spying(db) { String sql ->
            if (!saved && sql.contains('CSVWRITE') && sql.contains('"TRANSACTION"')) {
                saved = true
                new JdbcTemplate(db).execute("INSERT INTO PARTY (NAME) VALUES ('Late')")
                new JdbcTemplate(db).execute('INSERT INTO "TRANSACTION" (PARTY_ID) VALUES (2)')
            }
        })
        byte[] zip = service.exportCsvBundle()
        assertTrue(saved)
        new DataPortabilityService(db).importCsvBundle(zip)
        assertEquals([1L, 1L], ['PARTY', '"TRANSACTION"'].collect { new JdbcTemplate(db).queryForObject("SELECT COUNT(*) FROM ${it}" as String, Long) })
        new JdbcTemplate(db).execute("INSERT INTO PARTY (NAME) VALUES ('Next')")
    }

    @Test
    void hindiAndRupeeSurviveOnAWindowsComputer() {
        File java = new File(System.getProperty('java.home'), 'bin/java'), out = new File(temp, 'out.txt')
        String classes = System.getProperty('surefire.test.class.path') ?: System.getProperty('java.class.path')
        def p = new ProcessBuilder(java.path, '-Dfile.encoding=windows-1252', '-cp', classes, WindowsRun.name, temp.absolutePath).redirectErrorStream(true).redirectOutput(out).start()
        assertTrue(p.waitFor(90, TimeUnit.SECONDS))
        assertTrue(out.text.contains('SAME TEXT'), out.text)
    }

    /** Runs in a JVM of its own: the default charset cannot be changed later. */
    static class WindowsRun {
        static void main(String[] args) {
            String name = '\u091A\u093E\u0935\u0932 \u20B95 \u00E9'
            DataSource db = smallDb(new File(args[0]), name)
            def service = new DataPortabilityService(db)
            byte[] zip = service.exportCsvBundle()
            String csv = new String(entries(zip)['PARTY.csv'], 'UTF-8')
            service.importCsvBundle(zip)
            String back = new JdbcTemplate(db).queryForObject('SELECT NAME FROM PARTY', String)
            service.importSql(service.exportSql())
            String sql = new JdbcTemplate(db).queryForObject('SELECT NAME FROM PARTY', String)
            println "${java.nio.charset.Charset.defaultCharset()} zip ${csv.contains(name)} restored ${back == name} sql ${sql == name}"
            if (csv.contains(name) && back == name && sql == name) println 'SAME TEXT'
        }
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    /** Two linked tables and what a restore looks up, without the app around them. */
    DataSource smallDb() { smallDb(temp, 'Ramesh') }
    static DataSource smallDb(File backups, String name) {
        def db = new JdbcDataSource(url: "jdbc:h2:mem:small-${UUID.randomUUID()};DB_CLOSE_DELAY=-1", user: 'sa', password: '')
        def t = new JdbcTemplate(db)
        t.execute('CREATE TABLE PARTY (ID BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, NAME VARCHAR(99))')
        t.execute('CREATE TABLE "TRANSACTION" (ID BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, PARTY_ID BIGINT REFERENCES PARTY(ID))')
        t.execute('CREATE TABLE DOCUMENT (ID BIGINT PRIMARY KEY, FIRM_ID BIGINT, FILE_NAME VARCHAR(99), STORAGE_PATH VARCHAR(255))')
        t.execute('CREATE TABLE FIRM_SETTINGS (FIRM_ID BIGINT, BACKUP_DIRECTORY VARCHAR(255))')
        t.update('INSERT INTO FIRM_SETTINGS VALUES (-1, ?)', backups.absolutePath)
        t.update('INSERT INTO PARTY (NAME) VALUES (?)', name)
        t.execute('INSERT INTO "TRANSACTION" (PARTY_ID) VALUES (1)')
        return db
    }

    /** The same database, with every statement shown to onSql just before it runs. */
    private static DataSource spying(DataSource real, Closure onSql) { wrap(real, DataSource, onSql) as DataSource }
    private static Object wrap(Object real, Class type, Closure onSql) {
        Proxy.newProxyInstance(BackupFaultsTest.classLoader, [type] as Class[], { Object proxy, Method m, Object[] args ->
            if (type == Statement && m.name.startsWith('execute') && args) onSql(args[0].toString())
            Object result
            try { result = m.invoke(real, args) } catch (InvocationTargetException e) { throw e.cause }
            if (result instanceof Connection) return wrap(result, Connection, onSql)
            return result instanceof Statement && !(result instanceof PreparedStatement) ? wrap(result, Statement, onSql) : result
        } as InvocationHandler)
    }

    private void asAdmin(Closure body) {
        Long firm = app.firm
        TenantContext.clear()
        DryRun.signIn('admin', ['ROLE_ADMIN'])
        try { body.call() } finally { app.useFirm(firm, app.ownerLogin) }
    }
    private Map restoreAll(byte[] zip) {
        noteFiles()
        Map r = null
        asAdmin { r = app.answer(multipart('/admin/restore/csv').file(new MockMultipartFile('file', 'backup.zip', 'application/zip', zip))) }
        return r
    }
    private Map restoreFirm(byte[] zip) {
        noteFiles()
        Map r = null
        asAdmin { r = app.upload("/admin/firms/${app.firm}/import", zip) }
        app.cash = app.accounts.findAll().find { it.type?.name() == 'CASH' }?.id
        return r
    }
    private void sameBooks(Map r, Map before) {
        assertTrue(r.ok as boolean, "restore: ${r.msg}")
        assertEquals(before, app.picture(true))
    }
    private void booksAreRight() {
        app.verifyBooks()
        assertEquals([], app.problems)
    }
    private void attachBill() {
        Long sale = PathCases.busyFirm(app).sale as Long
        documents.uploadBillBytes('THE BILL'.bytes, 'bill.pdf', 'application/pdf', sale, null)
    }
    private Long docOf() { jdbc.queryForObject('SELECT ID FROM DOCUMENT WHERE FIRM_ID = ?', Long, app.firm) }
    private String pathOf() { jdbc.queryForObject('SELECT STORAGE_PATH FROM DOCUMENT WHERE FIRM_ID = ?', String, app.firm) }
    private void noteFiles() { written.addAll(jdbc.queryForList('SELECT STORAGE_PATH FROM DOCUMENT', String)) }
    private List<Long> changedBy() { jdbc.queryForList('SELECT CHANGED_BY_USER_ID FROM PERMISSION_AUDIT WHERE FIRM_ID = ? ORDER BY ID', Long, app.firm) }
    private Long settingsOf(Long firm) { jdbc.queryForObject('SELECT COUNT(*) FROM FIRM_SETTINGS WHERE FIRM_ID = ?', Long, firm) }

    static String text(byte[] raw) { new String(raw, 'UTF-8') }
    static Map<String, byte[]> entries(byte[] zip) {
        Map<String, byte[]> all = [:]
        new ZipInputStream(new ByteArrayInputStream(zip)).withCloseable { z -> for (def e = z.nextEntry; e; e = z.nextEntry) all[e.name] = z.readAllBytes() }
        return all
    }
    /** The backup with files changed; null leaves one out. */
    /** A file of a full backup as version 14 wrote it: without the two last steps in its history, and with the statement lines of then. */
    private static byte[] asVersion14(String name, byte[] raw, String statementLine = null) {
        if (name == 'manifest.json') return text(raw).replaceFirst(/sha256:\w+/, '').getBytes('UTF-8')
        if (name == 'flyway_schema_history.csv') return text(raw).readLines().findAll { !(it ==~ /"\d+","1[56]",.*/) }.join('\n').getBytes('UTF-8')
        if (name == 'TRANSACTION_RECONCILIATION.csv')
            return ('"BANK_STATEMENT_AMOUNT","BANK_STATEMENT_DATE","CREATED_AT","ID","FIRM_ID","RECONCILIATION_DATE","NOTES","CREATED_BY","STATUS","TRANSACTION_ID","MATCHED_PAYMENT_ID"\n' + (statementLine ?: '')).getBytes('UTF-8')
        if (name != 'schema.sql') return raw
        String old = text(raw).replaceFirst(/(?s)("STATUS" CHARACTER VARYING\(255\) NOT NULL),\s*"ACCOUNT_ID" BIGINT,\s*"DESCRIPTION" CHARACTER VARYING\(500\),\s*"MONEY_IN" BOOLEAN,\s*"MATCHED_REF" CHARACTER VARYING\(1300\)/, '$1, "TRANSACTION_ID" BIGINT NOT NULL, "MATCHED_PAYMENT_ID" BIGINT')
        assertTrue(old.contains('"MATCHED_PAYMENT_ID"'), 'the table of statement lines looks different now')
        return old.readLines().findAll { !it.contains('FK_STATEMENT_LINE_ACCOUNT') }.join('\n').getBytes('UTF-8')
    }

    static byte[] rewrite(byte[] zip, Closure<byte[]> change) {
        def out = new ByteArrayOutputStream()
        new ZipOutputStream(out).withCloseable { z ->
            entries(zip).each { name, raw ->
                byte[] now = change(name, raw)
                if (now != null) { z.putNextEntry(new ZipEntry(name)); z.write(now); z.closeEntry() }
            }
        }
        return out.toByteArray()
    }
}
