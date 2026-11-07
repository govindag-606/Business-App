package com.trading.app.service

import com.trading.app.entity.account.Account
import com.trading.app.entity.account.AccountCategory
import com.trading.app.entity.account.AccountType
import com.trading.app.entity.ledger.JournalLine
import com.trading.app.entity.ledger.VoucherType
import com.trading.app.exception.ValidationException
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.function.Executable

import java.time.LocalDate

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow
import static org.junit.jupiter.api.Assertions.assertThrows

@DisplayName("JournalService — Dr=Cr invariant")
class JournalServiceTest {

    JournalService service

    @BeforeEach
    void setUp() {
        // Dr=Cr invariant is pure validation — no persistence or seeder needed since
        // we only call validate() directly (never post()).
        service = new JournalService(null, null)
    }

    Account acc(String name, AccountCategory cat) {
        new Account(id: name.hashCode().abs(), accountHolderName: name,
                    type: AccountType.CASH, category: cat)
    }

    JournalLine dr(Account a, BigDecimal amount) {
        new JournalLine(account: a, debit: amount, credit: 0.0G)
    }

    JournalLine cr(Account a, BigDecimal amount) {
        new JournalLine(account: a, debit: 0.0G, credit: amount)
    }

    @Test
    @DisplayName("rejects fewer than two lines")
    void rejectsSingleLine() {
        def bank = acc("HDFC", AccountCategory.ASSET)
        assertThrows(ValidationException) {
            service.validate(VoucherType.JOURNAL, LocalDate.now(), [dr(bank, 100.0G)])
        }
    }

    @Test
    @DisplayName("rejects unbalanced entry (Dr != Cr)")
    void rejectsUnbalanced() {
        def bank = acc("HDFC", AccountCategory.ASSET)
        def sales = acc("Sales", AccountCategory.INCOME)
        assertThrows(ValidationException) {
            service.validate(VoucherType.SALE, LocalDate.now(),
                [dr(bank, 100.0G), cr(sales, 90.0G)])
        }
    }

    @Test
    @DisplayName("rejects a line with both debit and credit set")
    void rejectsBothSidesOnOneLine() {
        def bank  = acc("HDFC", AccountCategory.ASSET)
        def sales = acc("Sales", AccountCategory.INCOME)
        def bad   = new JournalLine(account: bank, debit: 50.0G, credit: 50.0G)
        assertThrows(ValidationException) {
            service.validate(VoucherType.SALE, LocalDate.now(), [bad, cr(sales, 50.0G)])
        }
    }

    @Test
    @DisplayName("rejects a line with neither debit nor credit")
    void rejectsEmptyLine() {
        def bank  = acc("HDFC", AccountCategory.ASSET)
        def sales = acc("Sales", AccountCategory.INCOME)
        def empty = new JournalLine(account: bank, debit: 0.0G, credit: 0.0G)
        assertThrows(ValidationException) {
            service.validate(VoucherType.SALE, LocalDate.now(), [empty, cr(sales, 50.0G)])
        }
    }

    @Test
    @DisplayName("rejects a line missing its account")
    void rejectsNullAccount() {
        def sales = acc("Sales", AccountCategory.INCOME)
        def orphan = new JournalLine(account: null, debit: 100.0G, credit: 0.0G)
        assertThrows(ValidationException) {
            service.validate(VoucherType.SALE, LocalDate.now(), [orphan, cr(sales, 100.0G)])
        }
    }

    @Test
    @DisplayName("accepts a balanced two-line entry (receipt from customer)")
    void acceptsBalancedTwoLine() {
        def bank  = acc("HDFC", AccountCategory.ASSET)
        def debt  = acc("Rajesh", AccountCategory.ASSET)
        assertDoesNotThrow({
            service.validate(VoucherType.RECEIPT, LocalDate.now(),
                [dr(bank, 1000.0G), cr(debt, 1000.0G)])
        } as Executable)
    }

    @Test
    @DisplayName("accepts a balanced three-line entry (loan EMI with interest split)")
    void acceptsBalancedThreeLineEMI() {
        def loan     = acc("PNB Loan",      AccountCategory.LIABILITY)
        def interest = acc("Interest Paid", AccountCategory.EXPENSE)
        def bank     = acc("HDFC",          AccountCategory.ASSET)
        // EMI 10,000 = 8,500 principal + 1,500 interest, paid from bank
        assertDoesNotThrow({
            service.validate(VoucherType.PAYMENT, LocalDate.now(),
                [dr(loan, 8500.0G), dr(interest, 1500.0G), cr(bank, 10000.0G)])
        } as Executable)
    }

    @Test
    @DisplayName("compares at 2-decimal scale — rejects paise-level drift")
    void catchesPaiseDrift() {
        def bank  = acc("HDFC",  AccountCategory.ASSET)
        def sales = acc("Sales", AccountCategory.INCOME)
        assertThrows(ValidationException) {
            service.validate(VoucherType.SALE, LocalDate.now(),
                [dr(bank, 100.00G), cr(sales, 100.01G)])
        }
    }
}
