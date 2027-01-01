package com.trading.app.config

import com.trading.app.entity.User
import com.trading.app.repository.*
import com.trading.app.security.TenantContext
import com.trading.app.service.AccountService
import com.trading.app.service.ChartOfAccountsSeeder
import com.trading.app.service.InventoryService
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
    @Autowired InventoryService         inventoryService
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
        fillEmptyStockValues()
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
            // Flyway has created the schema before this runs, so a failure here is unexpected.
            // Log it and let startup go on; the next startup retries the backfill.
            log.warn("Account.category backfill skipped: {}", e.message)
        }
    }

    // A DB built by the old ddl-auto=update (or a restored backup of one) still holds Hibernate's
    // enum CHECK lists, e.g. "TYPE" IN('SUPPLIER', 'BUYER'). V1 leaves them out so that adding an
    // enum value needs no migration; drop the stale ones here. The entity layer enforces the values
    // (@Enumerated STRING). Range checks such as firm_settings.overdue_threshold_days have no IN-list
    // and stay. H2 2.2 stores the clause as `col IN(...)`, with or without a space; a one-value enum
    // columns like TransactionCategory become `"CATEGORY" = '…'`. Only H2's automatic names (CONSTRAINT_<n>, which
    // Hibernate's unnamed checks get) are touched; checks named in a V script are kept.
    private void relaxEnumCheckConstraints() {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT tc.TABLE_NAME, tc.CONSTRAINT_NAME
                  FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS tc
                  JOIN INFORMATION_SCHEMA.CHECK_CONSTRAINTS cc
                    ON tc.CONSTRAINT_NAME = cc.CONSTRAINT_NAME AND tc.CONSTRAINT_SCHEMA = cc.CONSTRAINT_SCHEMA
                 WHERE tc.TABLE_SCHEMA = 'PUBLIC' AND tc.CONSTRAINT_TYPE = 'CHECK'
                   AND tc.CONSTRAINT_NAME LIKE 'CONSTRAINT\\_%' ESCAPE '\\'
                   AND (UPPER(cc.CHECK_CLAUSE) LIKE '% IN(%' OR UPPER(cc.CHECK_CLAUSE) LIKE '% IN (%'
                        OR REGEXP_LIKE(cc.CHECK_CLAUSE, '^"[A-Z_]+" = ''[A-Z_0-9]+''\$'))
            """)
            rows.each { row ->
                // Names come from INFORMATION_SCHEMA (a restored backup can set them): quote-escape both.
                String table = row.TABLE_NAME.toString().replace('"', '""')
                String name  = row.CONSTRAINT_NAME.toString().replace('"', '""')
                jdbc.execute("ALTER TABLE \"PUBLIC\".\"${table}\" DROP CONSTRAINT IF EXISTS \"${name}\"".toString())
                log.info("Dropped stale enum CHECK {} on {}", row.CONSTRAINT_NAME, row.TABLE_NAME)
            }
        } catch (Exception e) {
            log.warn("Could not relax enum check constraints: {}", e.message)
        }
    }

    private void seedAdminIfMissing() {
        boolean hasAdmin = userRepository.findAll().any { it.role == com.trading.app.security.Roles.ADMIN }
        if (!hasAdmin) {
            String password = adminPassword
            boolean generated = false
            if (!password) {
                // No app.admin.password set → generate a one-time random password and log it.
                password = UUID.randomUUID().toString().replace("-", "").substring(0, 16)
                generated = true
            }
            userRepository.save(new User(
                username             : adminUsername,
                passwordHash         : passwordEncoder.encode(password),
                role                 : com.trading.app.security.Roles.ADMIN,
                active               : true,
                // Generated one-time password → force change on first login.
                mustChangePassword   : generated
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

    // V12 empties every stock value, in this database and in an older backup that is restored: it is worked out from the
    // bills once here, and not only at a product's next bill.
    void fillEmptyStockValues() {
        Long caller = TenantContext.getUserId()
        jdbc.queryForList("SELECT DISTINCT i.firm_id FROM inventory i JOIN firm f ON f.id = i.firm_id WHERE i.stock_value IS NULL AND f.deleted_at IS NULL", Long).each { Long firmId ->
            try {
                TenantContext.setUserId(firmId)
                inventoryService.fillEmptyStockValues()
            } catch (Exception e) {
                log.warn("Stock values of firm {} not brought up to date; the next start tries again: {}", firmId, e.message)
            } finally {
                caller == null ? TenantContext.clear() : TenantContext.setUserId(caller)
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
