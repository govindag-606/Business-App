package com.trading.app.service

import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import org.springframework.transaction.annotation.Transactional

import static org.junit.jupiter.api.Assertions.assertEquals
import static org.junit.jupiter.api.Assertions.assertTrue

@SpringBootTest
@ActiveProfiles("test")
@Transactional
@DisplayName("ChartOfAccountsSeeder")
class ChartOfAccountsSeederTest {

    @Autowired ChartOfAccountsSeeder seeder
    @Autowired JdbcTemplate jdbc

    @Test
    @DisplayName("seeds exactly the SEEDED_ACCOUNTS list and is idempotent")
    void seedsAndIsIdempotent() {
        Long tenant = 90001L

        int first = seeder.seedForUser(tenant)
        assertEquals(ChartOfAccountsSeeder.SEEDED_ACCOUNTS.size(), first,
            "First seed should insert every row in SEEDED_ACCOUNTS")

        int count = jdbc.queryForObject(
            "SELECT COUNT(*) FROM account WHERE firm_id = ? AND is_system = TRUE",
            Integer, tenant)
        assertEquals(ChartOfAccountsSeeder.SEEDED_ACCOUNTS.size(), count)

        int second = seeder.seedForUser(tenant)
        assertEquals(0, second, "Second seed must be a no-op (idempotent)")
    }

    @Test
    @DisplayName("a firm's own account with the same name does not stand in for the system one")
    void ownAccountOfSameName() {
        Long tenant = 90004L
        jdbc.update("INSERT INTO account (firm_id, name, type, category, is_system, opening_balance, active, version) VALUES (?, 'Round Off', 'BANK', 'ASSET', FALSE, 0, TRUE, 0)", tenant)

        assertEquals(ChartOfAccountsSeeder.SEEDED_ACCOUNTS.size(), seeder.seedForUser(tenant))
        assertEquals(0, seeder.seedForUser(tenant))
    }

    @Test
    @DisplayName("every seeded account has a category; type is NULL (chart row marker)")
    void seededAccountsHaveCategory() {
        Long tenant = 90002L
        seeder.seedForUser(tenant)

        int missingCategory = jdbc.queryForObject(
            "SELECT COUNT(*) FROM account WHERE firm_id = ? AND is_system = TRUE AND category IS NULL",
            Integer, tenant)
        assertEquals(0, missingCategory, "No seeded account may have NULL category")

        int withType = jdbc.queryForObject(
            "SELECT COUNT(*) FROM account WHERE firm_id = ? AND is_system = TRUE AND type IS NOT NULL",
            Integer, tenant)
        assertEquals(0, withType, "Chart-of-accounts rows must have type=NULL; category classifies them")
    }

    @Test
    @DisplayName("every category is represented at least once")
    void allFiveCategoriesSeeded() {
        Long tenant = 90003L
        seeder.seedForUser(tenant)

        ["ASSET", "LIABILITY", "EQUITY", "INCOME", "EXPENSE"].each { cat ->
            int rows = jdbc.queryForObject(
                "SELECT COUNT(*) FROM account WHERE firm_id = ? AND category = ?",
                Integer, tenant, cat)
            assertTrue(rows > 0, "Expected at least one ${cat} account seeded, got ${rows}")
        }
    }
}
