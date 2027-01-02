package com.trading.app.dryrun

import com.trading.app.security.TenantContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.config.AutowireCapableBeanFactory
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping

import java.util.concurrent.Callable
import java.util.concurrent.Executors

import static org.junit.jupiter.api.Assertions.assertEquals
import static org.junit.jupiter.api.Assertions.assertTrue

/**
 * Runs every case of docs/end-to-end-test-cases.txt through the real screens; result table in target/dry-run-report.txt.
 * Its database is built by the same migration scripts as the real one, so the real constraints are tested too.
 */
@SpringBootTest(properties = ['spring.datasource.url=jdbc:h2:mem:dryrun;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE', 'spring.jpa.hibernate.ddl-auto=validate',
                              'spring.flyway.enabled=true', 'spring.flyway.baseline-on-migrate=true', 'spring.flyway.baseline-version=0'])
@AutoConfigureMockMvc(addFilters = false, print = MockMvcPrint.NONE)
class EndToEndDryRunTest {

    @Autowired AutowireCapableBeanFactory beans
    @Autowired @Qualifier('requestMappingHandlerMapping') RequestMappingHandlerMapping routes

    @AfterEach
    void signOut() {
        TenantContext.clear()
        SecurityContextHolder.clearContext()
    }

    private DryRun newRun() { new DryRun().tap { beans.autowireBean(it) } }

    @Test
    void everythingUnderOneRoof() {
        newRun().with {
            unlockAdmin()
            jdbc.execute('ALTER TABLE FIRM ALTER COLUMN ID RESTART WITH 1000')      // never the number of a login, so mixing the two up shows
            newFirm()      // stops here with one clear error if firms cannot be created at all
        }

        // Every case has its own firm, so the parts can run side by side.
        List<Closure> parts = StoryCase.parts() + EditCases.parts() + YearAccessCases.parts(routes) + PathCases.parts() + MoneyCases.parts() + TradeCases.parts() + CorrectionCases.parts(routes) + ImportCases.parts()
        def pool = Executors.newFixedThreadPool(6)
        Map<String, List<String>> results = [:], open = [:]
        try {
            pool.invokeAll(parts.collect { part -> { ->
                def app = newRun()
                try { part.call(app); return app } finally { signOut() }
            } as Callable<DryRun> })*.get().each { results.putAll(it.results); open.putAll(it.open.findAll { it.value }) }
        } finally { pool.shutdown() }

        def bad = results.findAll { it.value }
        def lines = { String mark, String id, List<String> notes -> ([mark + id] + notes.collect { '        ' + it }).join('\n') }
        String table = results.toSorted { it.key }.collect { id, wrong ->
            wrong ? lines('FAIL  ', id, wrong) : open[id] ? lines('OPEN  ', id, open[id]) : 'pass  ' + id }.join('\n')
        new File('target/dry-run-report.txt').setText("${results.size()} cases, ${bad.size()} failed, ${open.size()} waiting for the owner's decision\n\n${table}\n", 'UTF-8')

        def planned = new File('docs/end-to-end-test-cases.txt').readLines('UTF-8').findResults { def m = it =~ /^([A-Z]{2}-\d\d)  /; m ? m[0][1] : null }
        if (!DryRun.ONLY) assertEquals(planned.toSorted(), results.keySet().toSorted(), 'cases in the plan vs cases run')
        assertTrue(bad.isEmpty(), "${bad.size()} of ${results.size()} cases failed, see target/dry-run-report.txt:\n${table}")
    }
}
