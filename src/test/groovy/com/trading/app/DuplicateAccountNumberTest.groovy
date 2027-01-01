package com.trading.app

import com.trading.app.entity.Firm
import com.trading.app.entity.account.Account
import com.trading.app.entity.account.AccountType
import com.trading.app.exception.ValidationException
import com.trading.app.repository.FirmRepository
import com.trading.app.security.TenantContext
import com.trading.app.service.AccountService
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest

import static org.junit.jupiter.api.Assertions.*

@SpringBootTest
class DuplicateAccountNumberTest {
    @Autowired AccountService service
    @Autowired FirmRepository firms

    @AfterEach
    void clear() {
        TenantContext.clear()
    }

    @Test
    void reusedAccountNumberIsRejectedWithTheHolderName() {
        TenantContext.setUserId(firms.save(new Firm(name: "Account Number Firm")).id)
        def bank = service.createAccount(new Account(accountHolderName: "Main Bank", type: AccountType.BANK, accountNumber: "1234567890"))
        def loan = service.createAccount(new Account(accountHolderName: "Shop Loan", type: AccountType.LIABILITY))

        def onCreate = assertThrows(ValidationException) {
            service.createAccount(new Account(accountHolderName: "Other Loan", type: AccountType.LIABILITY, accountNumber: " 1234567890 "))
        }
        assertTrue(onCreate.message.contains("Main Bank"))
        assertThrows(ValidationException) {
            service.updateAccount(loan.id, AccountType.LIABILITY, "Shop Loan", null, "1234567890", null, null, 0.0G)
        }
        service.updateAccount(bank.id, AccountType.BANK, "Main Bank", "SBI", "1234567890", null, null, 0.0G)

        service.deactivateAccount(bank.id)
        def afterDeactivate = assertThrows(ValidationException) {
            service.createAccount(new Account(accountHolderName: "New Bank", type: AccountType.BANK, accountNumber: "1234567890"))
        }
        assertTrue(afterDeactivate.message.contains("deactivated"))
    }
}
