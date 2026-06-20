package com.trading.app.service

import com.trading.app.entity.Account
import com.trading.app.repository.AccountRepository
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
@Transactional
class AccountService {

    @Autowired AccountRepository accountRepository

    Account createAccount(Account account) {
        account.name = deriveName(account)
        accountRepository.save(account)
    }

    Account updateAccount(Long id, Account details) {
        def account = getById(id)
        account.type          = details.type
        account.bankName      = details.bankName
        account.accountNumber = details.accountNumber
        account.ifscCode      = details.ifscCode
        account.openingBalance = details.openingBalance ?: 0.0
        account.active        = details.active != null ? details.active : true
        account.name          = deriveName(account)
        accountRepository.save(account)
    }

    // CASH → "Cash in Hand"  |  BANK → bank name (e.g. "SBI")
    private String deriveName(Account account) {
        if (account.type == 'BANK') {
            return account.bankName?.trim() ?: 'Bank Account'
        }
        return 'Cash in Hand'
    }

    Account getById(Long id) {
        accountRepository.findById(id)
            .orElseThrow { new RuntimeException("Account not found: $id") }
    }

    // Returns the default cash account ("Cash in Hand") used as the implicit destination
    // for transaction initial payments. Seeded at app startup via StartupSeed.
    Account getDefaultCashAccount() {
        def cash = accountRepository.findAll()
            .findAll { it.active != false && it.type == "CASH" }
            .sort { it.id }
            .find { true }
        if (cash == null)
            throw new RuntimeException("No CASH account configured. Create one on the Accounts page.")
        return cash
    }

    // Returns all active accounts sorted: CASH first, then BANK, then by name
    List<Account> getAllAccounts() {
        accountRepository.findAll()
            .findAll { it.active != false }
            .sort { a, b -> (a.type <=> b.type) ?: (a.name <=> b.name) }
    }

    // Computes live balance for an account:
    //   openingBalance
    //   + advance payments RECEIVED into this account  (party pays us)
    //   - advance payments PAID from this account      (we pay party)
    //   - expenses debited from this account           (drawings, transport, etc.)
    BigDecimal computeBalance(Account account) {
        BigDecimal balance = account.openingBalance ?: 0.0
        balance += accountRepository.sumCashReceivedByAccountId(account.id) ?: 0.0
        balance -= accountRepository.sumCashPaidByAccountId(account.id) ?: 0.0
        balance += accountRepository.sumPaymentHistoryReceivedByAccountId(account.id) ?: 0.0
        balance -= accountRepository.sumPaymentHistoryPaidByAccountId(account.id) ?: 0.0
        balance -= accountRepository.sumExpensesByAccountId(account.id) ?: 0.0
        return balance
    }

    // Returns each account with its live balance — used by dashboard and account list
    List<Map> getAllAccountsWithBalance() {
        getAllAccounts().collect { account ->
            [
                account: account,
                balance: computeBalance(account)
            ]
        }
    }

    // Totals by account type (for dashboard + accounts page).
    // Pre-filters cash/bank lists here so Thymeleaf templates never need
    // Groovy closure syntax (which SpringEL doesn't support).
    Map getBalanceSummary() {
        def all          = getAllAccountsWithBalance()
        def cashAccounts = all.findAll { it.account.type == 'CASH' }
        def bankAccounts = all.findAll { it.account.type == 'BANK' }
        BigDecimal cash  = cashAccounts.sum { it.balance } ?: 0.0
        BigDecimal bank  = bankAccounts.sum { it.balance } ?: 0.0
        [
            cashTotal   : cash,
            bankTotal   : bank,
            grandTotal  : cash + bank,
            accounts    : all,
            cashAccounts: cashAccounts,
            bankAccounts: bankAccounts
        ]
    }
}
