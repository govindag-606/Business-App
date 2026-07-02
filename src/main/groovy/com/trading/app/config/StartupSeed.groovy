package com.trading.app.config

import com.trading.app.entity.Account
import com.trading.app.entity.AccountType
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
    @Autowired AdvanceRefundRepository  advanceRefundRepository
    @Autowired ProductRepository        productRepository
    @Autowired AccountRepository        accountRepository
    @Autowired ExpenseRepository        expenseRepository
    @Autowired InventoryRepository      inventoryRepository
    @Autowired FirmSettingsRepository   firmSettingsRepository
    @Autowired UserRepository           userRepository
    @Autowired PasswordEncoder          passwordEncoder

    @Value('${app.admin.username:admin}')  String adminUsername
    @Value('${app.admin.password:admin123}') String adminPassword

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
            userRepository.save(new User(
                username     : adminUsername,
                passwordHash : passwordEncoder.encode(adminPassword),
                role         : "ADMIN",
                active       : true
            ))
            log.info("Seeded ADMIN user '{}' (change password after first login)", adminUsername)
        }
    }

    private void logRowCounts() {
        log.info("=== DB row counts on startup ===")
        log.info("  users          : {}", userRepository.count())
        log.info("  parties        : {}", partyRepository.count())
        log.info("  products       : {}", productRepository.count())
        log.info("  accounts       : {}", accountRepository.count())
        log.info("  transactions   : {}", transactionRepository.count())
        log.info("  paymentHistory : {}", paymentHistoryRepository.count())
        log.info("  cashPayments   : {}", cashPaymentRepository.count())
        log.info("  advanceRefunds : {}", advanceRefundRepository.count())
        log.info("  expenses       : {}", expenseRepository.count())
        log.info("  inventory      : {}", inventoryRepository.count())
        log.info("  firmSettings   : {}", firmSettingsRepository.count())
        log.info("================================")
    }
}
