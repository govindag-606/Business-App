package com.trading.app.config

import com.trading.app.entity.User
import com.trading.app.repository.*
import com.trading.app.service.AccountService
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.CommandLineRunner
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

    @Value('${app.admin.username:admin}')  String adminUsername
    @Value('${app.admin.password:}')       String adminPassword

    @Override
    void run(String... args) {
        // Cash account is now per-firm and seeded by AdminUserController when a
        // firm user is created — no startup-time cash seed needed.
        seedAdminIfMissing()
        logRowCounts()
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
