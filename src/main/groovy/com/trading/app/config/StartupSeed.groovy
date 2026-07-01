package com.trading.app.config

import com.trading.app.entity.Account
import com.trading.app.entity.AccountType
import com.trading.app.repository.*
import com.trading.app.service.AccountService
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.CommandLineRunner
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

    @Override
    void run(String... args) {
        boolean hasCash = accountService.getAllAccounts().any { it.type == AccountType.CASH }
        if (!hasCash) {
            def cash = new Account(
                type           : AccountType.CASH,
                openingBalance : 0.0,
                active         : true
            )
            accountService.createAccount(cash)
        }
        logRowCounts()
    }

    private void logRowCounts() {
        log.info("=== DB row counts on startup ===")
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
