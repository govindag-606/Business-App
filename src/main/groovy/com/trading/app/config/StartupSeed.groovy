package com.trading.app.config

import com.trading.app.entity.Account
import com.trading.app.entity.AccountType
import com.trading.app.service.AccountService
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.CommandLineRunner
import org.springframework.stereotype.Component

// Seed a default Cash in Hand account on first startup. ddl-auto=create-drop wipes
// the DB each restart, so this ensures the app always has a usable cash account
// without the user needing to create one manually.
@Component
class StartupSeed implements CommandLineRunner {

    @Autowired AccountService accountService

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
    }
}
