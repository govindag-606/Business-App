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
import com.trading.app.repository.FirmSettingsRepository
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
    @PackageScope final FirmSettingsRepository firmSettingsRepository
    @PackageScope final com.trading.app.repository.IncomeRepository incomeRepository
    @PackageScope final com.trading.app.repository.AccountTransferRepository accountTransferRepository

    AccountService(AccountRepository accountRepository, CashPaymentRepository cashPaymentRepository, PaymentHistoryRepository paymentHistoryRepository, ExpenseRepository expenseRepository, FirmSettingsRepository firmSettingsRepository, com.trading.app.repository.IncomeRepository incomeRepository, com.trading.app.repository.AccountTransferRepository accountTransferRepository) {
        this.accountRepository = accountRepository
        this.cashPaymentRepository = cashPaymentRepository
        this.paymentHistoryRepository = paymentHistoryRepository
        this.expenseRepository = expenseRepository
        this.firmSettingsRepository = firmSettingsRepository
        this.incomeRepository = incomeRepository
        this.accountTransferRepository = accountTransferRepository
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
        accountRepository.save(account)
    }

    /**
     * Update account details (type, bank details, opening balance).
     * Updates derived name based on account type.
     * Prevents changing account type to CASH if another active CASH account already exists.
     * NOTE: Use deactivateAccount() to deactivate accounts — active status is NOT modified here.
     */
    @Transactional
    Account updateAccount(Long id, AccountType type, String accountHolderName, String bankName,
                          String accountNumber, String ifscCode, String bankBranch,
                          BigDecimal openingBalance) {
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

        account.type              = type
        account.accountHolderName = accountHolderName
        account.bankName          = bankName
        account.accountNumber     = accountNumber
        account.ifscCode          = ifscCode
        account.bankBranch        = bankBranch
        account.openingBalance    = openingBalance ?: 0.0
        normalizeBankFields(account)
        // DO NOT modify account.active here — use deactivateAccount() method for explicit deactivation
        accountRepository.save(account)
    }

    // CASH accounts must not hold bank-only fields. For BANK accounts, empty strings
    // become NULL so the unique constraint on account_number doesn't trip when multiple
    // banks are recorded without their account number (multiple NULLs are allowed; multiple
    // ""s collide).
    private void normalizeBankFields(Account account) {
        if (account.type == AccountType.CASH) {
            account.bankName          = null
            account.accountNumber     = null
            account.ifscCode          = null
            account.bankBranch        = null
            return
        }
        // BANK + LIABILITY both carry lender/holder identification fields; blanks → null to respect UK on account_number
        account.bankName          = blankToNull(account.bankName)
        account.accountNumber     = blankToNull(account.accountNumber)
        account.ifscCode          = blankToNull(account.ifscCode)
        account.bankBranch        = blankToNull(account.bankBranch)
    }

    private static String blankToNull(String s) {
        return (s == null || s.trim().isEmpty()) ? null : s.trim()
    }

    // CASH → "Cash in Hand"  |  BANK → bank name (e.g. "SBI")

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

    // Returns all active accounts sorted: CASH first, then BANK, then LIABILITY, then by name
    List<Account> getAllAccounts() {
        accountRepository.findAll()
            .findAll { it.active != false }
            .sort { a, b -> (a.type <=> b.type) ?: (a.accountHolderName <=> b.accountHolderName) }
    }

    // Active CASH + BANK only. Use this for payment / expense / income forms where
    // picking a LIABILITY account would record a non-sensical cash movement.
    List<Account> getAssetAccounts() {
        getAllAccounts().findAll { it.type == AccountType.CASH || it.type == AccountType.BANK }
    }

    // Belt against URL-poking: ensures a LIABILITY account can't become the account on an
    // Expense / Income / CashPayment / PaymentHistory row (any cash-flow entity). Those entities
    // never affect LIABILITY.computeBalance (which is transfer-only), so letting them through
    // would silently leave the loan balance wrong.
    void assertNotLiability(Account account, String flow) {
        if (account?.type == AccountType.LIABILITY) {
            throw new ValidationException(
                "${flow} cannot be booked against a LIABILITY account ('${account.accountHolderName}'). " +
                "Use 'Transfer between my accounts' to move money to/from a loan."
            )
        }
    }

    // Computes live balance for an account.
    //
    // CASH / BANK (assets):
    //   openingBalance
    //   + CashPayments RECEIVED      (party → us)
    //   − CashPayments PAID          (us → party)
    //   + PaymentHistory sale-side   (customer settled an invoice)
    //   − PaymentHistory purchase-side (we settled a supplier invoice)
    //   − Expenses                   (owner drawings, transport, rent, …)
    //   + Secondary Income           (bank interest, owner capital, refunds, asset sales)
    //   + AccountTransfers IN
    //   − AccountTransfers OUT
    //
    // LIABILITY (loan payable): returns "amount still owed" — signs on transfers flipped.
    //   openingBalance (amount owed at start)
    //   − AccountTransfers IN  (money came INTO the loan tracker = repayment → owed goes down)
    //   + AccountTransfers OUT (money came OUT of the loan tracker = fresh borrowing → owed goes up)
    //   Non-transfer flows (CashPayment, PaymentHistory, Expense, Income) are REJECTED at the
    //   service layer (see assertNotLiability) and filtered out of the UI dropdowns via
    //   getAssetAccounts(). This branch returns early — it does NOT fall through to the asset
    //   formula, so a bug that slipped a non-transfer row onto a LIABILITY account would silently
    //   leave the balance stale. The service guard is the belt; this comment is the suspenders.
    BigDecimal computeBalance(Account account) {
        BigDecimal opening = account.openingBalance ?: 0.0
        if (account.type == AccountType.LIABILITY) {
            BigDecimal transfersIn  = accountTransferRepository.sumIncomingByAccountId(account.id) ?: 0.0
            BigDecimal transfersOut = accountTransferRepository.sumOutgoingByAccountId(account.id) ?: 0.0
            return opening - transfersIn + transfersOut
        }
        BigDecimal balance = opening
        balance += accountRepository.sumCashReceivedByAccountId(account.id) ?: 0.0
        balance -= accountRepository.sumCashPaidByAccountId(account.id) ?: 0.0
        balance += accountRepository.sumPaymentHistoryReceivedByAccountId(account.id) ?: 0.0
        balance -= accountRepository.sumPaymentHistoryPaidByAccountId(account.id) ?: 0.0
        balance -= accountRepository.sumExpensesByAccountId(account.id) ?: 0.0
        balance += incomeRepository.sumByAccountId(account.id) ?: 0.0
        balance += accountTransferRepository.sumIncomingByAccountId(account.id) ?: 0.0
        balance -= accountTransferRepository.sumOutgoingByAccountId(account.id) ?: 0.0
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

        // Count references across all sources via lightweight COUNT queries
        // (no entity hydration — these are indexed FK columns).
        long cashPaymentRefs    = cashPaymentRepository.countByAccountId(id)
        long paymentHistoryRefs = paymentHistoryRepository.countByAccountId(id)
        long expenseRefs        = expenseRepository.countByAccountId(id)
        long incomeRefs         = incomeRepository.countByAccountId(id)
        long transferRefs       = accountTransferRepository.countByFromAccountIdOrToAccountId(id, id)

        if (cashPaymentRefs + paymentHistoryRefs + expenseRefs + incomeRefs + transferRefs > 0) {
            def parts = []
            if (cashPaymentRefs    > 0) parts << "${cashPaymentRefs} cash payment(s)"
            if (paymentHistoryRefs > 0) parts << "${paymentHistoryRefs} transaction payment(s)"
            if (expenseRefs        > 0) parts << "${expenseRefs} expense(s)"
            if (incomeRefs         > 0) parts << "${incomeRefs} income entry(ies)"
            if (transferRefs       > 0) parts << "${transferRefs} transfer(s)"
            throw new ValidationException(
                "Cannot deactivate account '${account.accountHolderName}': " +
                "${parts.join(', ')} reference it. Delete or reassign those records first."
            )
        }

        // Detach from firm settings if this account was the default bank for invoices —
        // otherwise invoice rendering silently drops the bank block on a stale FK.
        // @TenantId scopes findAll() to the current firm.
        def firmRows = firmSettingsRepository.findAll()
        if (!firmRows.isEmpty()) {
            def firm = firmRows.first()
            if (firm.defaultBankAccountId != null && firm.defaultBankAccountId == id) {
                firm.defaultBankAccountId = null
                firmSettingsRepository.save(firm)
            }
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
        def all               = getAllAccountsWithBalance()
        def cashAccounts      = all.findAll { it.account.type == AccountType.CASH }
        def bankAccounts      = all.findAll { it.account.type == AccountType.BANK }
        def liabilityAccounts = all.findAll { it.account.type == AccountType.LIABILITY }
        // Negatives banner: asset accounts only (a non-zero liability is normal, not an alert)
        def negatives         = (cashAccounts + bankAccounts).findAll { it.balance < 0 }
        BigDecimal cash       = cashAccounts.sum      { it.balance } ?: 0.0
        BigDecimal bank       = bankAccounts.sum      { it.balance } ?: 0.0
        BigDecimal liabilities = liabilityAccounts.sum { it.balance } ?: 0.0
        def assetAccounts     = cashAccounts + bankAccounts
        [
            cashTotal         : cash,
            bankTotal         : bank,
            liabilityTotal    : liabilities,
            grandTotal        : cash + bank,              // asset side only (cash + bank); unchanged semantics for existing readers
            netPosition       : cash + bank - liabilities, // cash + bank − loans owed; new, for callers that want it
            accounts          : all,
            assetAccounts     : assetAccounts,             // CASH + BANK combined, for dashboard tiles
            cashAccounts      : cashAccounts,
            bankAccounts      : bankAccounts,
            liabilityAccounts : liabilityAccounts,
            negatives         : negatives
        ]
    }
}
