package com.trading.app.service
import groovy.transform.PackageScope
import com.trading.app.exception.InvalidPartyException
import com.trading.app.exception.ValidationException

import com.trading.app.entity.account.Account
import com.trading.app.entity.account.AccountType
import com.trading.app.repository.AccountRepository
import com.trading.app.repository.CashPaymentRepository
import com.trading.app.repository.PaymentHistoryRepository
import com.trading.app.repository.ExpenseRepository
import com.trading.app.security.TenantContext
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class AccountService {

    @PackageScope final AccountRepository accountRepository
    @PackageScope final CashPaymentRepository cashPaymentRepository
    @PackageScope final PaymentHistoryRepository paymentHistoryRepository
    @PackageScope final ExpenseRepository expenseRepository

    AccountService(AccountRepository accountRepository, CashPaymentRepository cashPaymentRepository, PaymentHistoryRepository paymentHistoryRepository, ExpenseRepository expenseRepository) {
        this.accountRepository = accountRepository
        this.cashPaymentRepository = cashPaymentRepository
        this.paymentHistoryRepository = paymentHistoryRepository
        this.expenseRepository = expenseRepository
    }

    /**
     * Create a new account (CASH or BANK).
     * Atomically creates and assigns a derived name based on account type.
     * Prevents creation of multiple CASH accounts — only 1 cash account is allowed.
     */
    @Transactional
    Account createAccount(Account account) {
        // Set tenant ID from current security context
        Long currentUserId = TenantContext.getUserId()
        if (currentUserId == null || currentUserId == -1L) {
            throw new IllegalStateException("No tenant context available for account creation")
        }
        account.ownerUserId = currentUserId

        if (account.type == AccountType.CASH) {
            def existingCash = accountRepository.findAll()
                .findAll { it.active != false && it.type == AccountType.CASH }
            if (!existingCash.isEmpty()) {
                throw new ValidationException(
                    "A CASH account already exists. Only one cash account is allowed. " +
                    "Please use the existing 'Cash in Hand' account or deactivate it first."
                )
            }
        }
        normalizeBankFields(account)
        account.name = deriveName(account)
        accountRepository.save(account)
    }

    /**
     * Update account details (type, bank details, opening balance).
     * Updates derived name based on account type.
     * Prevents changing account type to CASH if another active CASH account already exists.
     * NOTE: Use deactivateAccount() to deactivate accounts — active status is NOT modified here.
     */
    @Transactional
    Account updateAccount(Long id, AccountType type, String name, String bankName,
                          String accountNumber, String ifscCode, String bankBranch, BigDecimal openingBalance) {
        // Set tenant ID from current security context
        Long currentUserId = TenantContext.getUserId()
        if (currentUserId == null || currentUserId == -1L) {
            throw new IllegalStateException("No tenant context available for account update")
        }
        def account = getById(id)
        // Ensure the tenant ID is set (should already exist, but set for safety)
        account.ownerUserId = currentUserId

        // Check if trying to change to CASH type when a different CASH account exists
        if (type == AccountType.CASH && account.type != AccountType.CASH) {
            def existingCash = accountRepository.findAll()
                .findAll { it.active != false && it.type == AccountType.CASH }
            if (!existingCash.isEmpty()) {
                throw new ValidationException(
                    "Cannot change account type to CASH. A CASH account already exists. " +
                    "Only one cash account is allowed."
                )
            }
        }

        account.type          = type
        account.bankName      = bankName
        account.accountNumber = accountNumber
        account.ifscCode      = ifscCode
        account.bankBranch    = bankBranch
        account.openingBalance = openingBalance ?: 0.0
        // DO NOT modify account.active here — use deactivateAccount() method for explicit deactivation
        normalizeBankFields(account)
        account.name          = deriveName(account)
        accountRepository.save(account)
    }

    // CASH accounts must not hold bank-only fields. For BANK accounts, empty strings
    // become NULL so the unique constraint on account_number doesn't trip when multiple
    // banks are recorded without their account number (multiple NULLs are allowed; multiple
    // ""s collide).
    private void normalizeBankFields(Account account) {
        if (account.type == AccountType.CASH) {
            account.bankName      = null
            account.accountNumber = null
            account.ifscCode      = null
            account.bankBranch    = null
            return
        }
        account.bankName      = blankToNull(account.bankName)
        account.accountNumber = blankToNull(account.accountNumber)
        account.ifscCode      = blankToNull(account.ifscCode)
        account.bankBranch    = blankToNull(account.bankBranch)
    }

    private static String blankToNull(String s) {
        return (s == null || s.trim().isEmpty()) ? null : s.trim()
    }

    // CASH → "Cash in Hand"  |  BANK → bank name (e.g. "SBI")
    private String deriveName(Account account) {
        if (account.type == AccountType.BANK) {
            return account.bankName?.trim() ?: 'Bank Account'
        }
        return 'Cash in Hand'
    }

    Account getById(Long id) {
        accountRepository.findById(id)
            .orElseThrow { new InvalidPartyException("Account not found: $id") }
    }

    // Returns the default cash account ("Cash in Hand") used as the implicit destination
    // for transaction initial payments. Seeded at app startup via StartupSeed.
    Optional<Account> findDefaultCashAccount() {
        Optional.ofNullable(accountRepository.findAll()
            .findAll { it.active != false && it.type == AccountType.CASH }
            .sort { it.id }
            .find { true })
    }

    Account getDefaultCashAccount() {
        findDefaultCashAccount().orElseThrow {
            new ValidationException("No CASH account configured. Create one on the Accounts page.")
        }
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

    /**
     * Deactivate (soft-delete) an account by marking it inactive.
     * Prevents deletion but removes from active account lists.
     * Only succeeds if no live transactions reference this account.
     *
     * @param id Account ID to deactivate
     * @throws RuntimeException if transactions/payments/expenses reference this account
     */
    @Transactional
    void deactivateAccount(Long id) {
        def account = getById(id)

        // Check for cash payments using this account
        def cashPayments = cashPaymentRepository.findByAccountId(id)
        if (!cashPayments.empty) {
            throw new ValidationException(
                "Cannot deactivate account '${account.name}': ${cashPayments.size()} cash payment(s) reference it. " +
                "Delete or reassign those payments first."
            )
        }

        // Check for transaction payment history using this account
        def paymentHistories = paymentHistoryRepository.findByAccountId(id)
        if (!paymentHistories.empty) {
            throw new ValidationException(
                "Cannot deactivate account '${account.name}': ${paymentHistories.size()} transaction payment(s) reference it. " +
                "Delete or reassign those payments first."
            )
        }

        // Check for expenses using this account
        def expenses = expenseRepository.findByAccountId(id)
        if (!expenses.empty) {
            throw new ValidationException(
                "Cannot deactivate account '${account.name}': ${expenses.size()} expense(s) reference it. " +
                "Delete or reassign those expenses first."
            )
        }

        // Safe to deactivate
        account.active = false
        accountRepository.save(account)
    }

    // Totals by account type (for dashboard + accounts page).
    // Pre-filters cash/bank lists here so Thymeleaf templates never need
    // Groovy closure syntax (which SpringEL doesn't support).
    @Transactional(readOnly = true)
    Map getBalanceSummary() {
        def all          = getAllAccountsWithBalance()
        def cashAccounts = all.findAll { it.account.type == AccountType.CASH }
        def bankAccounts = all.findAll { it.account.type == AccountType.BANK }
        // Pre-compute the negative-balance subset for the warning banner —
        // Thymeleaf's SpEL .?[balance < 0] projection on a List<Map> returns null
        // (no MapAccessor inside the filter), so it must be done in Groovy.
        def negatives    = all.findAll { it.balance < 0 }
        BigDecimal cash  = cashAccounts.sum { it.balance } ?: 0.0
        BigDecimal bank  = bankAccounts.sum { it.balance } ?: 0.0
        [
            cashTotal   : cash,
            bankTotal   : bank,
            grandTotal  : cash + bank,
            accounts    : all,
            cashAccounts: cashAccounts,
            bankAccounts: bankAccounts,
            negatives   : negatives
        ]
    }
}
