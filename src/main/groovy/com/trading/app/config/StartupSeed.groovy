package com.trading.app.config

import com.trading.app.entity.User
import com.trading.app.repository.*
import com.trading.app.service.AccountService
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

    @Value('${app.admin.username:admin}')  String adminUsername
    @Value('${app.admin.password:}')       String adminPassword

    @Override
    void run(String... args) {
        // Cash account is now per-firm and seeded by AdminUserController when a
        // firm user is created — no startup-time cash seed needed.
        seedAdminIfMissing()
        relaxEnumCheckConstraints()
        logRowCounts()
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
