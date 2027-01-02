package com.trading.app.service
import groovy.transform.PackageScope
import com.trading.app.exception.InvalidPartyException
import com.trading.app.exception.ValidationException

import com.trading.app.entity.account.Account
import com.trading.app.entity.account.AccountCategory
import com.trading.app.entity.account.AccountType
import com.trading.app.entity.ledger.PaymentMode
import com.trading.app.repository.AccountRepository
import com.trading.app.repository.CashPaymentRepository
import com.trading.app.repository.PaymentHistoryRepository
import com.trading.app.repository.ExpenseRepository
import com.trading.app.repository.FirmSettingsRepository
import com.trading.app.security.TenantContext
import com.trading.app.util.FinancialYears
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate

@Service
class AccountService {

    @PackageScope final AccountRepository accountRepository
    @PackageScope final CashPaymentRepository cashPaymentRepository
    @PackageScope final PaymentHistoryRepository paymentHistoryRepository
    @PackageScope final ExpenseRepository expenseRepository
    @PackageScope final FirmSettingsRepository firmSettingsRepository
    @PackageScope final com.trading.app.repository.IncomeRepository incomeRepository
    @PackageScope final com.trading.app.repository.AccountTransferRepository accountTransferRepository
    @PackageScope final JournalService journalService

    AccountService(AccountRepository accountRepository, CashPaymentRepository cashPaymentRepository, PaymentHistoryRepository paymentHistoryRepository, ExpenseRepository expenseRepository, FirmSettingsRepository firmSettingsRepository, com.trading.app.repository.IncomeRepository incomeRepository, com.trading.app.repository.AccountTransferRepository accountTransferRepository, JournalService journalService) {
        this.accountRepository = accountRepository
        this.cashPaymentRepository = cashPaymentRepository
        this.paymentHistoryRepository = paymentHistoryRepository
        this.expenseRepository = expenseRepository
        this.firmSettingsRepository = firmSettingsRepository
        this.incomeRepository = incomeRepository
        this.accountTransferRepository = accountTransferRepository
        this.journalService = journalService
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
        account.firmId = currentUserId

        if (account.type == AccountType.CASH) {
            if (!activeCashAccounts().isEmpty()) {
                throw new ValidationException(
                    "A CASH account already exists. Only one cash account is allowed. " +
                    "Please use the existing 'Cash in Hand' account or deactivate it first."
                )
            }
        }
        normalizeBankFields(account)
        assertAccountNumberFree(account.accountNumber, null)
        // Same mapping as StartupSeed, so reports include the account before the next restart.
        if (account.category == null) account.category = categoryFor(account.type)
        def saved = accountRepository.save(account)
        postOpeningCapitalJournal(saved)
        return saved
    }

    /** The only category a Cash / Bank / Loan sub-type can post to; null for any other type. */
    static AccountCategory categoryFor(AccountType type) {
        if (type in [AccountType.CASH, AccountType.BANK]) return AccountCategory.ASSET
        return type == AccountType.LIABILITY ? AccountCategory.LIABILITY : null
    }

    /** The payment instrument that matches an account: a cash account is paid in CASH, anything else
     *  (a bank account) moves by transfer. Used when a payment carries no instrument of its own, so
     *  the stored mode never contradicts the account (CashPaymentController enforces the same pairing). */
    static PaymentMode defaultModeFor(Account account) {
        account?.type == AccountType.CASH ? PaymentMode.CASH : PaymentMode.BANK_TRANSFER
    }

    // Opening balance = pre-existing position when the firm started using the app.
    // Post the standard double-entry on account creation:
    //   CASH/BANK  : Dr Account                 / Cr Capital A/c              (owner-funded)
    //   LIABILITY  : Dr Opening Balance Equity  / Cr Loan A/c                 (pre-existing debt)
    // Historical loans are NOT owner contributions, so they land in Opening Balance Equity
    // (a contra-equity account) rather than inflating/deflating Capital A/c. Capital A/c
    // reflects only true owner contributions (opening cash + OWNER_CAPITAL via income form).
    // Idempotent via sourceRef "accountOpening:${id}" so the backfill never double-posts.
    private void postOpeningCapitalJournal(Account account) {
        BigDecimal opening = account.openingBalance ?: 0.0G
        if (opening.signum() <= 0) return
        def capital = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("Capital A/c")
        def openingEquity = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("Opening Balance Equity")
        if (capital == null) return   // chart not seeded yet; backfill will catch it later

        def lines
        String narration
        if (account.type == AccountType.LIABILITY) {
            if (openingEquity == null) return  // chart not fully seeded; backfill will catch it
            lines = [ journalService.debit (openingEquity, opening),
                      journalService.credit(account,       opening) ]
            narration = "Opening balance for ${account.accountHolderName} — pre-existing loan at app start"
        } else {
            lines = [ journalService.debit (account, opening),
                      journalService.credit(capital, opening) ]
            narration = "Opening balance for ${account.accountHolderName} — owner's capital"
        }
        // An opening balance is what was there when the year began, not on the day it is typed (NEW-B).
        journalService.post(
            com.trading.app.entity.ledger.VoucherType.JOURNAL,
            FinancialYears.startOf(LocalDate.now()),
            narration,
            lines,
            null,
            "accountOpening:${account.id}" as String,
            null
        )
    }

    /**
     * Update account details (type, bank details, and opening balance IF the account
     * has not yet been used). Opening balance is editable only while the account has
     * zero activity — once any CashPayment / PaymentHistory / Expense / Income /
     * AccountTransfer references it, the opening is frozen as a historical fact.
     * When an edit is accepted, the stale opening-balance journal is deleted and
     * re-posted with the new amount (same sourceRef, so idempotency holds).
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
        // Before any field changes: the lookup would otherwise auto-flush the duplicate.
        if (type != AccountType.CASH) assertAccountNumberFree(blankToNull(accountNumber), id)
        // Ensure the tenant ID is set (should already exist, but set for safety)
        account.firmId = currentUserId

        // Check if trying to change to CASH type when a different CASH account exists
        if (type == AccountType.CASH && account.type != AccountType.CASH) {
            if (!activeCashAccounts().isEmpty()) {
                throw new ValidationException(
                    "Cannot change account type to CASH. A CASH account already exists. " +
                    "Only one cash account is allowed."
                )
            }
        }

        BigDecimal incoming = openingBalance ?: 0.0G
        boolean openingChanged = incoming.compareTo(account.openingBalance ?: 0.0G) != 0
        // Money and loan accounts sit on opposite sides of the books, so the opening voucher must follow.
        boolean sideChanged = categoryFor(type) != categoryFor(account.type)
        if ((openingChanged || sideChanged) && !isAccountUnused(id)) {
            throw new ValidationException(
                (openingChanged ? "Opening balance cannot be changed" : "A Cash/Bank account and a loan cannot be swapped") +
                " — this account already has activity (payments, expenses, income, transfers, loan or asset entries). " +
                "Create a new account instead.")
        }

        if (openingChanged || sideChanged) journalService.requireOpenYear("accountOpening:${id}" as String, "The opening balance of '${account.accountHolderName}'")

        account.type              = type
        account.category          = categoryFor(type) ?: account.category
        account.accountHolderName = accountHolderName
        account.bankName          = bankName
        account.accountNumber     = accountNumber
        account.ifscCode          = ifscCode
        account.bankBranch        = bankBranch

        account.openingBalance    = incoming
        normalizeBankFields(account)
        // DO NOT modify account.active here — use deactivateAccount() method for explicit deactivation
        def saved = accountRepository.save(account)
        if (openingChanged || sideChanged) {
            journalService.deleteBySourceRef("accountOpening:${id}" as String)
            postOpeningCapitalJournal(saved)
        }
        return saved
    }

    // True if nothing references this account. Loans and assets leave vouchers only, no row pointing here.
    boolean isAccountUnused(Long accountId) {
        long refs = (cashPaymentRepository.countByAccountId(accountId) ?: 0L) +
                    (paymentHistoryRepository.countByAccountId(accountId) ?: 0L) +
                    (expenseRepository.countByAccountId(accountId) ?: 0L) +
                    (incomeRepository.countByAccountId(accountId) ?: 0L) +
                    (accountTransferRepository.countByFromAccountIdOrToAccountId(accountId, accountId) ?: 0L) +
                    journalLineRepository.countJournalOnlyMovements(accountId)
        return refs == 0L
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

    // uk_account_firm_number also covers deactivated accounts.
    private void assertAccountNumberFree(String number, Long selfId) {
        if (number == null) return
        def holder = accountRepository.findAll().find { it.id != selfId && it.accountNumber == number }
        if (holder) {
            String state = holder.active == false ? " (deactivated)" : ""
            throw new ValidationException(
                "Account number is already used by '${holder.accountHolderName}'${state}. " +
                "Enter a different number.")
        }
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
        Optional.ofNullable(activeCashAccounts()
            .sort { it.id }
            .find { true })
    }

    private List<Account> activeCashAccounts() {
        accountRepository.findAll()
            .findAll { it.active != false && it.type == AccountType.CASH }
    }

    Account getDefaultCashAccount() {
        findDefaultCashAccount().orElseThrow {
            new ValidationException("There is no cash account yet. Add one under Money, Cash and bank.")
        }
    }

    /** Active chart-of-accounts (system) account by name for the current firm, or null — for controllers. */
    Account findSystemAccount(String name) {
        Account account = accountRepository.findFirstByIsSystemTrueAndAccountHolderName(name)
        return account?.active != false ? account : null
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

    /**
     * The one rule for every screen that moves money (bill payment, cash payment, expense, income, transfer,
     * loan, asset): it goes into or out of an active Cash or Bank account. A loan has its own screens, and
     * ledger rows (Sales, Capital, a party) never hold money; computeBalance would not count either.
     */
    static Account requireMoneyAccount(Account account, String flow) {
        if (account == null) throw new ValidationException("${flow}: pick a Cash or Bank account.")
        if (!(account.type in [AccountType.CASH, AccountType.BANK])) {
            throw new ValidationException(
                "${flow}: '${account.accountHolderName}' is not a Cash or Bank account. " +
                "For a loan use 'Loan received' or 'Loan paid back'.")
        }
        if (account.active == false) throw new ValidationException("${flow}: account '${account.accountHolderName}' is deactivated.")
        return account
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
    //   + Journal-only vouchers (loan EMI, asset purchase/disposal), net Dr − Cr
    //
    // LIABILITY (loan payable): returns "amount still owed" — signs on transfers flipped.
    //   openingBalance (amount owed at start)
    //   − AccountTransfers IN  (money came INTO the loan tracker = repayment → owed goes down)
    //   + AccountTransfers OUT (money came OUT of the loan tracker = fresh borrowing → owed goes up)
    //   − Journal-only vouchers, net Dr − Cr (EMI principal debits the loan → owed goes down)
    //   Non-transfer flows (CashPayment, PaymentHistory, Expense, Income) are REJECTED at the
    //   service layer (see requireMoneyAccount) and filtered out of the UI dropdowns via
    //   getAssetAccounts(). This branch returns early — it does NOT fall through to the asset
    //   formula, so a bug that slipped a non-transfer row onto a LIABILITY account would silently
    //   leave the balance stale. The service guard is the belt; this comment is the suspenders.
    BigDecimal computeBalance(Account account) {
        BigDecimal opening = account.openingBalance ?: 0.0
        if (account.type == AccountType.LIABILITY) {
            BigDecimal transfersIn  = accountTransferRepository.sumIncomingByAccountId(account.id) ?: 0.0
            BigDecimal transfersOut = accountTransferRepository.sumOutgoingByAccountId(account.id) ?: 0.0
            return opening - transfersIn + transfersOut - journalOnlyMovements(account)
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
        balance += journalOnlyMovements(account)
        return balance
    }

    private BigDecimal journalOnlyMovements(Account account) {
        // Chart rows (type = null) are read from the ledger elsewhere; leave their figure as it was.
        if (journalLineRepository == null || account.type == null) return 0.0G
        return journalLineRepository.sumJournalOnlyMovements(account.id) ?: 0.0G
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

        // It would leave every list but stay in the balance sheet.
        BigDecimal held = computeBalance(account)
        if (held.signum() != 0) {
            throw new ValidationException(
                "Cannot deactivate account '${account.accountHolderName}': " +
                (account.type == AccountType.LIABILITY ? "₹${held} is still owed on it. Repay it first." : "it still holds ₹${held}. Transfer it first.") +
                " If only the opening balance is wrong, edit it to 0.")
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
    //
    // Chart-of-accounts rows (type = NULL — Capital, Debtors, Creditors, Sales, etc.) are
    // surfaced in `chartAccounts` buckets grouped by category so the UI can show the full
    // ledger, not just user-pickable CASH/BANK/LIABILITY. Balances are ledger-driven (via
    // LedgerReportService.accountBalance → sum of journal lines).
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

        // Chart rows (type = NULL): group by category, read balance from the ledger.
        // Not getAllAccounts(): a deactivated chart row keeps its journal lines, so it stays listed.
        def chartRows = accountRepository.findAll()
            .findAll { it.type == null && it.category != null }
            .sort { it.accountHolderName }
        def chartByCategory = [:].withDefault { [] }
        chartRows.each { a ->
            BigDecimal bal = ledgerBalance(a)
            if (bal.signum() != 0) {
                chartByCategory[a.category.name()] << [account: a, balance: bal]
            }
        }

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
            negatives         : negatives,
            chartByCategory   : chartByCategory             // Capital, Debtors, Creditors, etc., grouped
        ]
    }

    // Ledger-driven balance for a chart-of-accounts row. Reads sum(Dr − Cr) from journal_line.
    // Signed on the account's natural side (ASSET/EXPENSE positive on Dr; LIABILITY/EQUITY/INCOME on Cr).
    @PackageScope @org.springframework.beans.factory.annotation.Autowired
    com.trading.app.service.LedgerReportService ledgerReportService

    // Field-injected (constructor unchanged); used by computeBalance.
    @PackageScope @Autowired
    com.trading.app.repository.JournalLineRepository journalLineRepository

    private BigDecimal ledgerBalance(Account a) {
        if (ledgerReportService == null) return 0.0G
        return ledgerReportService.accountBalance(a, java.time.LocalDate.of(1900,1,1), java.time.LocalDate.now())
    }
}
