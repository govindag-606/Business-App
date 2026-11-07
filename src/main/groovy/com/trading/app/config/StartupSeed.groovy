package com.trading.app.config

import com.trading.app.entity.User
import com.trading.app.repository.*
import com.trading.app.service.AccountService
import com.trading.app.service.ChartOfAccountsSeeder
import com.trading.app.service.JournalBackfillService
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.CommandLineRunner
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Component
// Seed a default Cash in Hand account on first startup, then log a per-table row
// snapshot so anything weird (empty DB after a botched restore, schema drift,
// surprise data loss) is visible immediately in the logs.
@Component
class StartupSeed implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(StartupSeed.class)

    @Autowired AccountService           accountService
    @Autowired PartyRepository          partyRepository
    @Autowired TransactionRepository    transactionRepository
    @Autowired PaymentHistoryRepository paymentHistoryRepository
    @Autowired CashPaymentRepository    cashPaymentRepository
    @Autowired ProductRepository        productRepository
    @Autowired AccountRepository        accountRepository
    @Autowired ExpenseRepository        expenseRepository
    @Autowired InventoryRepository      inventoryRepository
    @Autowired FirmSettingsRepository   firmSettingsRepository
    @Autowired UserRepository           userRepository
    @Autowired PasswordEncoder          passwordEncoder
    @Autowired JdbcTemplate             jdbc
    @Autowired ChartOfAccountsSeeder    chartOfAccountsSeeder
    @Autowired JournalBackfillService   journalBackfillService

    @Value('${app.admin.username:admin}')  String adminUsername
    @Value('${app.admin.password:}')       String adminPassword

    @Override
    void run(String... args) {
        // Cash account is now per-firm and seeded by AdminUserController when a
        // firm user is created — no startup-time cash seed needed.
        seedAdminIfMissing()
        relaxEnumCheckConstraints()
        backfillAccountCategory()
        migrateLedgerTypeToNull()
        chartOfAccountsSeeder.seedForAllFirmUsers()
        try {
            // Idempotent — each source is keyed on sourceRef; replays only missing rows.
            def stats = journalBackfillService.replayAll()
            log.info("Journal backfill stats on startup: {}", stats)
        } catch (Exception e) {
            log.warn("Journal backfill on startup failed: {}", e.message)
        }
        logRowCounts()
    }

    // Phase 1a transition: the old AccountType.LEDGER value was a placeholder for chart-of-
    // accounts rows while Account.type was @NotNull. Those rows now carry type=NULL and
    // are classified by `category` alone. This UPDATE cleans up any surviving LEDGER rows
    // from the transitional period. Idempotent — once no rows match, the enum value can
    // be deleted entirely.
    private void migrateLedgerTypeToNull() {
        try {
            int rows = jdbc.update("UPDATE account SET type = NULL WHERE type = 'LEDGER'")
            if (rows > 0) log.info("Migrated {} chart-of-accounts rows from type=LEDGER to NULL", rows)
        } catch (Exception e) {
            log.warn("LEDGER→NULL migration skipped: {}", e.message)
        }
    }

    // Phase 0 of the accounting refactor: existing Account rows pre-date the
    // `category` column (ASSET/LIABILITY/EQUITY/INCOME/EXPENSE). Map the legacy
    // `type` enum (CASH/BANK/LIABILITY) to the standard 5-category classification
    // so journal postings have a correct side to settle on. Idempotent — the
    // WHERE category IS NULL guard makes repeat runs a no-op.
    //
    // ponytail: inline UPDATE instead of a repository/migration framework. One-time
    // backfill, zero config. Upgrade path = Flyway when schema changes get adversarial.
    private void backfillAccountCategory() {
        try {
            int cashBank = jdbc.update(
                "UPDATE account SET category = 'ASSET' " +
                "WHERE category IS NULL AND type IN ('CASH','BANK')"
            )
            int liab = jdbc.update(
                "UPDATE account SET category = 'LIABILITY' " +
                "WHERE category IS NULL AND type = 'LIABILITY'"
            )
            if (cashBank + liab > 0) {
                log.info("Backfilled Account.category: {} ASSET (CASH/BANK), {} LIABILITY", cashBank, liab)
            }
        } catch (Exception e) {
            // Table or column missing on a fresh DB where ddl-auto hasn't run yet is harmless —
            // Hibernate creates the column on the first @Entity load; the next startup backfills.
            log.warn("Account.category backfill skipped: {}", e.message)
        }
    }

    // ddl-auto=update on H2 does NOT widen check constraints Hibernate once wrote
    // (e.g. CHECK type IN ('SUPPLIER','BUYER','BOTH')). When we add a new enum
    // value (PROPRIETOR on party, LIABILITY on account), inserts fail with a stale
    // constraint. Drop any check on those enum columns on startup and let the entity
    // layer be the enforcer (@Enumerated STRING parses enum names, no silent corruption).
    //
    // ponytail: drops ALL check constraints on these two columns. Upgrade path = Flyway
    // migrations once we care about reversible, auditable schema evolution.
    private void relaxEnumCheckConstraints() {
        dropAllCheckConstraints("PARTY")
        dropAllCheckConstraints("ACCOUNT")
    }

    private void dropAllCheckConstraints(String table) {
        try {
            // Drop ONLY the stale enum-value CHECKs on the TYPE column (clauses like `type IN (...)`).
            // Leaves @DecimalMin / @DecimalMax / NOT NULL derived checks in place so the DB stays a
            // real safety net for any future raw-SQL write path. H2 2.x stores the clause in
            // INFORMATION_SCHEMA.CHECK_CONSTRAINTS; TYPE columns on PARTY and ACCOUNT are both named
            // "TYPE". Match "TYPE" + "IN (" (case-insensitive) to catch only enum-list checks.
            List<String> names = jdbc.queryForList("""
                SELECT tc.CONSTRAINT_NAME
                  FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS tc
                  JOIN INFORMATION_SCHEMA.CHECK_CONSTRAINTS cc
                    ON tc.CONSTRAINT_NAME = cc.CONSTRAINT_NAME
                 WHERE tc.TABLE_NAME = ? AND tc.CONSTRAINT_TYPE = 'CHECK'
                   AND UPPER(cc.CHECK_CLAUSE) LIKE '%TYPE%'
                   AND UPPER(cc.CHECK_CLAUSE) LIKE '% IN (%'
            """, String.class, table)
            names.each { name ->
                jdbc.execute("ALTER TABLE ${table} DROP CONSTRAINT IF EXISTS \"${name}\"".toString())
                log.info("Dropped stale enum CHECK {} on {}.type", name, table)
            }
        } catch (Exception e) {
            log.warn("Could not relax check constraints on {}: {}", table, e.message)
        }
    }

    private void seedAdminIfMissing() {
        boolean hasAdmin = userRepository.findAll().any { it.role == "ADMIN" }
        if (!hasAdmin) {
            String password = adminPassword
            boolean generated = false
            if (!password) {
                // No app.admin.password set → generate a one-time random password and log it.
                password = UUID.randomUUID().toString().replace("-", "").substring(0, 16)
                generated = true
            }
            userRepository.save(new User(
                username     : adminUsername,
                passwordHash : passwordEncoder.encode(password),
                role         : "ADMIN",
                active       : true
            ))
            if (generated) {
                log.warn("============================================================")
                log.warn(" No app.admin.password configured. Generated one-time password:")
                log.warn("   username: {}", adminUsername)
                log.warn("   password: {}", password)
                log.warn(" Change immediately after first login.")
                log.warn("============================================================")
            } else {
                log.info("Seeded ADMIN user '{}' (change password after first login)", adminUsername)
            }
        }
    }

    private void logRowCounts() {
        log.info("=== DB row counts on startup ===")
        [users: userRepository, accounts: accountRepository]
            .each { name, repo -> log.info("  {}: {}", name.padRight(15), repo.count()) }
        log.info("================================")
    }
}
