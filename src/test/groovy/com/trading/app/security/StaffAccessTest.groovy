package com.trading.app.security

import com.trading.app.repository.UserRepository
import com.trading.app.service.DataPortabilityService
import jakarta.persistence.EntityManagerFactory
import org.hibernate.SessionFactory
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockHttpSession
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder

import java.util.concurrent.atomic.AtomicInteger

import static org.junit.jupiter.api.Assertions.*
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post

/** Real logins through the real filters, on a database built by the migration scripts. */
@SpringBootTest(properties = ['spring.datasource.url=jdbc:h2:mem:staffaccess;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE', 'spring.jpa.hibernate.ddl-auto=validate',
                              'spring.flyway.enabled=true', 'spring.flyway.baseline-on-migrate=true', 'spring.flyway.baseline-version=0',
                              'spring.jpa.properties.hibernate.generate_statistics=true', 'app.admin.password=admin-test-1'])
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
class StaffAccessTest {

    private static final String PASSWORD = 'test-pass-1', ENDED = '/login?ended'
    private static final AtomicInteger RUN = new AtomicInteger()

    @Autowired MockMvc mvc
    @Autowired UserRepository users
    @Autowired JdbcTemplate jdbc
    @Autowired EntityManagerFactory emf
    @Autowired DataPortabilityService backup

    private String tag, chief
    private MockHttpSession admin, boss
    private Long firm

    @BeforeEach
    void newFirm() {
        tag = "t${RUN.incrementAndGet()}"; chief = "${tag}chief"
        admin = login('admin', 'admin-test-1')
        send(admin, '/admin/firms', [firmName: "Firm ${tag}", username: chief, password: PASSWORD])
        firm = users.findByUsername(chief).get().firmId
        boss = login(chief)
    }

    // ---- M1: a session ends when the access behind it changes ----

    @Test
    void switchedOffOrRemovedStaffCannotGoOn() {
        ['deactivate', 'delete'].each { how ->
            Long id = staff(how, 'FIRM_EDITOR'); def session = login("${tag}${how}")
            assertNotNull(send(session, '/parties', party("before ${how}")).redirectedUrl); assertEquals(1, parties("before ${how}"))
            send(boss, "/firm/users/${id}/${how}")
            assertEquals(ENDED, send(session, '/parties', party("after ${how}")).redirectedUrl, how)
            assertEquals(0, parties("after ${how}")); assertTrue(session.invalid)
        }
        assertTrue(page(new MockHttpSession(), '/login?ended=').contentAsString.contains('sign in again'))
    }

    @Test
    void everybodyOfASwitchedOffFirmIsSignedOut() {
        staff('ed', 'FIRM_EDITOR'); def session = login("${tag}ed")
        send(admin, "/admin/firms/${firm}/deactivate")
        assertEquals(ENDED, page(session, '/parties').redirectedUrl); assertEquals(ENDED, page(boss, '/parties').redirectedUrl)
        assertEquals('/login?disabled', tryLogin(chief, PASSWORD).response.redirectedUrl)
    }

    @Test
    void aChangedRoleEndsTheSession() {
        Long id = staff('ed', 'FIRM_EDITOR'); def session = login("${tag}ed"), ajax = login("${tag}ed")
        send(boss, "/firm/users/${id}/role", [role: 'FIRM_VIEWER'])
        assertEquals(ENDED, send(session, '/parties', party('demoted')).redirectedUrl); assertEquals(0, parties('demoted'))
        def json = mvc.perform(get('/api/products/1/stock').session(ajax).header('Accept', '*/*')).andReturn().response
        assertEquals(401, json.status); assertNull(json.redirectedUrl)
        def again = login("${tag}ed")
        assertEquals(200, page(again, '/parties').status); assertEquals(403, send(again, '/parties', party('demoted')).status)
    }

    @Test
    void aTickedRightGivenOrTakenEndsTheSession() {
        Long id = staff('vi', 'FIRM_VIEWER'); def session = login("${tag}vi")
        send(boss, "/firm/users/${id}/update", [role: 'FIRM_VIEWER', capabilities: 'CAN_EXPORT'])
        assertEquals(ENDED, page(session, '/transactions/export').redirectedUrl, 'given')
        session = login("${tag}vi"); assertEquals(200, page(session, '/transactions/export').status)
        send(boss, "/firm/users/${id}/update", [role: 'FIRM_VIEWER'])
        assertEquals(ENDED, page(session, '/transactions/export').redirectedUrl, 'taken')
    }

    @Test
    void aPasswordResetEndsTheOpenSessionsAndForcesAChange() {
        Long id = staff('ed', 'FIRM_EDITOR')
        [[boss, "/firm/users/${id}/reset-password", 'reset-by-boss'], [admin, "/admin/firms/${firm}/users/${id}/reset-password", 'reset-by-admin']].each { who, url, fresh ->
            def open = login("${tag}ed", users.findById(id).get().mustChangePassword ? 'my-own-1' : PASSWORD)
            send(who, url, [newPassword: fresh]); assertEquals(ENDED, page(open, '/parties').redirectedUrl, url)
            def forced = login("${tag}ed", fresh)
            assertEquals('/me/change-password', page(forced, '/parties').redirectedUrl)
            assertFalse(page(forced, '/me/change-password').contentAsString.contains('name="currentPassword"'))
            send(forced, '/me/change-password', [newPassword: PASSWORD, confirmPassword: PASSWORD])
            assertEquals(200, page(forced, '/parties').status); login("${tag}ed")
        }
        def open = login("${tag}ed")
        assertFalse(page(admin, "/admin/users/${id}/change-password").contentAsString.contains('name="currentPassword"'))
        send(admin, "/admin/users/${id}/change-password", [newPassword: 'set-by-admin', confirmPassword: 'set-by-admin'])
        assertEquals(ENDED, page(open, '/parties').redirectedUrl)
    }

    @Test
    void myOwnPasswordNeedsTheCurrentOne() {
        def other = login(chief), next = [newPassword: 'changed-1', confirmPassword: 'changed-1']
        assertTrue(page(boss, '/me/change-password').contentAsString.contains('name="currentPassword"'))
        [[:], [currentPassword: ''], [currentPassword: 'wrong-one']].each { send(boss, '/me/change-password', next + it); login(chief) }
        send(boss, '/me/change-password', next + [currentPassword: PASSWORD])
        assertEquals(200, page(boss, '/parties').status, 'my own session goes on'); assertEquals(200, page(boss, '/products').status)
        assertEquals(ENDED, page(other, '/parties').redirectedUrl, 'my other session'); login(chief, 'changed-1')
    }

    @Test
    void noWayAroundTheCurrentPassword() {
        send(boss, "/firm/users/${users.findByUsername(chief).get().id}/reset-password", [newPassword: 'changed-1'])
        login(chief)
        Long me = users.findByUsername('admin').get().id
        assertEquals('/me/change-password', page(admin, "/admin/users/${me}/change-password").redirectedUrl)
        send(admin, "/admin/users/${me}/change-password", [newPassword: 'changed-1', confirmPassword: 'changed-1'])
        login('admin', 'admin-test-1')
    }

    // ---- M2, L1, L2, L4: ticked rights ----

    @Test
    void tickedRightsWork() {
        staff('vi', 'FIRM_VIEWER', 'CAN_EXPORT'); staff('ed', 'FIRM_EDITOR', 'CAN_IMPORT_BILL'); staff('no', 'FIRM_EDITOR')
        def viewer = login("${tag}vi"), editor = login("${tag}ed"), none = login("${tag}no")
        assertEquals(200, page(viewer, '/transactions/export').status); assertEquals(403, page(editor, '/transactions/export').status)
        assertEquals(200, page(editor, '/transactions/import-bill').status); assertEquals(403, page(none, '/transactions/import-bill').status)
        assertTrue(page(editor, '/transactions').contentAsString.contains('/transactions/import-bill'))
    }

    @Test
    void aViewerCannotImportBills() {
        Long id = staff('vi', 'FIRM_VIEWER'); grant(id, 'CAN_IMPORT_BILL'); def viewer = login("${tag}vi")
        assertTrue(jdbc.queryForObject('SELECT COUNT(*) FROM user_capability WHERE user_id = ?', Long, id) == 1)
        assertEquals(403, page(viewer, '/transactions/import-bill').status)
        assertEquals(403, send(viewer, '/transactions/import-bill/none/commit', [direction: 'PURCHASE', productId: 1, quantity: 1, rate: 1]).status)
    }

    @Test
    void onlyTheOwnerAndTheAdminDownloadABackup() {
        Long id = staff('ed', 'FIRM_EDITOR'); grant(id, 'CAN_BACKUP_RESTORE'); grant(id, 'CAN_MANAGE_USERS'); def editor = login("${tag}ed")
        ['/backup', '/backup/download', '/firm/users'].each { assertEquals(403, page(editor, it).status, it) }
        assertFalse(page(editor, '/settings').contentAsString.contains('href="/backup"'))
        assertTrue(page(boss, '/settings').contentAsString.contains('href="/backup"'))
        ['/backup', '/backup/download'].each { assertEquals(200, page(boss, it).status, it) }
        assertEquals(200, page(admin, "/admin/firms/${firm}/backup").status)
    }

    @Test
    void rightsThatDoNothingForStaffAreNotOffered() {
        Long id = staff('ed', 'FIRM_EDITOR', 'CAN_EXPORT')
        [[boss, '/firm/users'], [admin, "/admin/firms/${firm}/users"]].each { who, base ->
            ["${base}/new", "${base}/${id}/edit"].each { url ->
                String html = page(who, url).contentAsString
                ['CAN_EXPORT', 'CAN_IMPORT_BILL'].each { assertTrue(html.contains("value=\"${it}\""), "${it} on ${url}") }
                ['CAN_MANAGE_USERS', 'CAN_BACKUP_RESTORE'].each { assertFalse(html.contains("value=\"${it}\""), "${it} on ${url}") }
            }
        }
        send(boss, "/firm/users/${id}/update", [role: 'FIRM_EDITOR', capabilities: 'CAN_MANAGE_USERS'])
        assertEquals(0L, jdbc.queryForObject('SELECT COUNT(*) FROM user_capability WHERE user_id = ?', Long, id))
    }

    // ---- M4: a firm that was switched off can be switched on again ----

    @Test
    void aSwitchedOffFirmStaysInTheListAndComesBack() {
        send(admin, "/admin/firms/${firm}/deactivate")
        String html = page(admin, '/admin/firms').contentAsString
        assertTrue(html.contains("Firm ${tag}")); assertTrue(html.contains("/admin/firms/${firm}/activate")); assertTrue(html.contains('Deactivated'))
        ['users', 'backup', 'delete', 'deactivate'].each { assertFalse(html.contains("/admin/firms/${firm}/${it}\""), "${it} is refused while the firm is off") }
        send(admin, "/admin/firms/${firm}/activate")
        assertEquals(1L, jdbc.queryForObject('SELECT COUNT(*) FROM firm WHERE name = ?', Long, "Firm ${tag}".toString()), 'no second firm')
        assertTrue(page(admin, '/admin/firms').contentAsString.contains("/admin/firms/${firm}/deactivate"))
        assertEquals(200, page(login(chief), '/parties').status)
    }

    @Test
    void aDeletedFirmDoesNotComeBack() {
        send(admin, "/admin/firms/${firm}/delete")
        assertFalse(page(admin, '/admin/firms').contentAsString.contains("Firm ${tag}<"))
        send(admin, "/admin/firms/${firm}/activate")
        assertNotNull(jdbc.queryForObject('SELECT deleted_at FROM firm WHERE id = ?', Date, firm))
        assertFalse(page(admin, '/admin/firms').contentAsString.contains("Firm ${tag}<"))
    }

    // ---- what must go on working ----

    @Test
    void everyRoleCanStillWork() {
        staff('ed', 'FIRM_EDITOR'); staff('vi', 'FIRM_VIEWER'); def editor = login("${tag}ed"), viewer = login("${tag}vi")
        [boss, editor].eachWithIndex { who, i -> send(who, '/parties', party("Work ${i}")); assertEquals(1, parties("Work ${i}")) }
        [boss, editor, viewer].each { who -> ['/', '/parties', '/transactions'].each { assertEquals(200, page(who, it).status, it) } }
        assertEquals(403, send(viewer, '/parties', party('by viewer')).status); assertEquals(200, page(admin, '/admin/firms').status)
    }

    @Test
    void theLastAdminStays() {
        Long id = users.findByUsername(chief).get().id
        send(admin, "/admin/firms/${firm}/users/${id}/deactivate"); send(admin, "/admin/firms/${firm}/users/${id}/delete")
        send(admin, "/admin/firms/${firm}/users/${id}/role", [role: 'FIRM_VIEWER'])
        assertEquals(200, page(boss, '/firm/users').status)
    }

    @Test
    void theCheckAddsNoQuery() {
        staff('ed', 'FIRM_EDITOR', 'CAN_EXPORT'); def editor = login("${tag}ed"), statistics = emf.unwrap(SessionFactory).statistics
        [boss, editor, admin].each { who ->
            statistics.clear(); page(who, '/.well-known/x')
            assertTrue(statistics.prepareStatementCount <= 2, "${statistics.prepareStatementCount} queries; it was 2 before the check")
        }
    }

    @Test
    void afterARestoreTheAdminSignsInWithThePasswordOfTheBackup() {
        byte[] zip = backup.exportCsvBundle()
        String old = jdbc.queryForObject("SELECT password_hash FROM app_user WHERE username = 'admin'", String)
        jdbc.update("UPDATE app_user SET password_hash = (SELECT password_hash FROM app_user WHERE username = ?) WHERE username = 'admin'", chief)
        admin = login('admin')
        def result = mvc.perform(multipart('/admin/restore/csv').file(new MockMultipartFile('file', 'backup.zip', 'application/zip', zip)).session(admin).header('Accept', 'text/html')).andReturn()
        assertEquals('/login', result.response.redirectedUrl); assertTrue(admin.invalid)
        assertTrue(result.flashMap.success?.toString()?.contains('password from that backup'), "message: ${result.flashMap}")
        assertTrue(mvc.perform(get('/login').flashAttrs(result.flashMap as Map<String, Object>)).andReturn().response.contentAsString.contains('password from that backup'))
        assertEquals(old, jdbc.queryForObject("SELECT password_hash FROM app_user WHERE username = 'admin'", String)); login('admin', 'admin-test-1')
    }

    // ---- helpers ----

    private def tryLogin(String user, String password) { mvc.perform(post('/login').param('username', user).param('password', password)).andReturn() }
    private MockHttpSession login(String user, String password = PASSWORD) {
        def result = tryLogin(user, password)
        assertEquals('/', result.response.redirectedUrl, "login of ${user}")
        result.request.session as MockHttpSession
    }
    private MockHttpServletResponse page(MockHttpSession session, String url) { perform(session, get(url)) }
    private MockHttpServletResponse send(MockHttpSession session, String url, Map fields = [:]) {
        perform(session, fields.inject(post(url)) { request, name, value -> request.param(name as String, value as String) })
    }
    private MockHttpServletResponse perform(MockHttpSession session, MockHttpServletRequestBuilder request) {
        mvc.perform(request.session(session).header('Accept', 'text/html')).andReturn().response
    }
    private Long staff(String name, String role, String right = null) {
        send(boss, '/firm/users', [username: tag + name, password: PASSWORD, role: role] + (right ? [capabilities: right] : [:]))
        users.findByUsername(tag + name).get().id
    }
    /** A row an older version may have stored. */
    private void grant(Long user, String right) {
        jdbc.update('INSERT INTO user_capability (user_id, capability, firm_id, date_created) VALUES (?, ?, ?, CURRENT_TIMESTAMP)', user, right, firm)
    }
    private static Map party(String name) { [name: name, type: 'BUYER', category: 'INDIVIDUAL', phone: '9876543210', address: 'Jaipur', openingBalance: '0'] }
    private long parties(String name) { jdbc.queryForObject('SELECT COUNT(*) FROM party WHERE firm_id = ? AND name = ?', Long, firm, name) }
}
