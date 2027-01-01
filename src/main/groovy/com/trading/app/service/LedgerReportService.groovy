package com.trading.app.service

import com.trading.app.entity.account.Account
import com.trading.app.entity.account.AccountCategory
import com.trading.app.entity.account.AccountType
import com.trading.app.entity.ledger.JournalEntry
import com.trading.app.entity.ledger.JournalLine
import com.trading.app.repository.AccountRepository
import com.trading.app.repository.JournalEntryRepository
import com.trading.app.repository.JournalLineRepository
import com.trading.app.util.FinancialYears
import com.trading.app.util.LedgerGroup
import groovy.transform.PackageScope
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

import java.math.RoundingMode
import java.time.LocalDate

/**
 * Reports computed over the double-entry ledger (journal_line).
 *
 * Sign convention follows standard accounting:
 *   ASSET / EXPENSE : natural debit  → balance = sum(Dr − Cr)
 *   LIABILITY / EQUITY / INCOME : natural credit → balance = sum(Cr − Dr)
 */
@Service
class LedgerReportService {

    private static final LocalDate BEGINNING = LocalDate.of(1900, 1, 1)

    @PackageScope final JournalLineRepository journalLineRepository
    @PackageScope final JournalEntryRepository journalEntryRepository
    @PackageScope final AccountRepository accountRepository

    LedgerReportService(JournalLineRepository journalLineRepository,
                        JournalEntryRepository journalEntryRepository,
                        AccountRepository accountRepository) {
        this.journalLineRepository = journalLineRepository
        this.journalEntryRepository = journalEntryRepository
        this.accountRepository = accountRepository
    }

    /** Balance for a single account between dates, with sign flipped to natural side.
     *  Opening balance is NOT added here — it's posted as a journal entry at account
     *  creation (AccountService.postOpeningCapitalJournal) so sum(journal lines) already
     *  carries it. Field remains for display only. */
    BigDecimal accountBalance(Account a, LocalDate from, LocalDate to) {
        BigDecimal signed = journalLineRepository.sumSignedBalance(a.id, from, to) ?: 0.0G
        return normaliseToNaturalSide(a.category, signed).setScale(2, RoundingMode.HALF_UP)
    }

    /**
     * Balance Sheet as of a given date (defaults to today).
     * Returns map with: assets, liabilities, equity, netWorth, imbalance.
     * Each bucket is a list of [account, balance, group]. "imbalance" should be zero;
     * any non-zero value means a bug (unbalanced journal) and should be flagged.
     * A party is listed on the side its balance is on today: a customer we owe money to is a
     * creditor, whatever its type, so "to receive" and "to pay" are never netted across parties.
     * The two GST ledgers are netted, as in Tally's Duties & Taxes: to pay, or credit left when more was paid than collected.
     */
    @Transactional(readOnly = true)
    Map getBalanceSheet(LocalDate asOf = LocalDate.now()) {
        // Include inactive accounts too: a deactivated account with historical journal lines must still appear so TB stays balanced.
        def all = accountRepository.findAll().findAll { it.category != null }
        Map<Long, BigDecimal> signed = signedBalances(BEGINNING, asOf)

        boolean gstCredit = (all.findAll { LedgerGroup.of(it) == LedgerGroup.DUTIES_AND_TAXES }.sum { signed[it.id] ?: 0.0G } ?: 0.0G) > 0

        Map<AccountCategory, List> bucket = [:].withDefault { [] }
        all.each { Account a ->
            BigDecimal dr = money(signed[a.id])
            if (dr.signum() == 0) return
            LedgerGroup group = LedgerGroup.of(a, dr)
            if (group == LedgerGroup.DUTIES_AND_TAXES && gstCredit) group = LedgerGroup.GST_CREDIT
            AccountCategory side = group in [LedgerGroup.SUNDRY_DEBTORS, LedgerGroup.GST_CREDIT]         ? AccountCategory.ASSET :
                                   group in [LedgerGroup.SUNDRY_CREDITORS, LedgerGroup.DUTIES_AND_TAXES] ? AccountCategory.LIABILITY : a.category
            bucket[side] << [account: a, balance: normaliseToNaturalSide(side, dr), group: group]
        }
        List assets      = bucket[AccountCategory.ASSET]    .sort { -it.balance }
        List liabilities = bucket[AccountCategory.LIABILITY].sort { -it.balance }
        List equity      = bucket[AccountCategory.EQUITY]   .sort { -it.balance }

        BigDecimal assetTotal     = total(assets)
        BigDecimal liabilityTotal = total(liabilities)
        BigDecimal equityTotal    = total(equity)

        // Profit not yet moved to Capital belongs to the owner too (Tally's "Profit & Loss A/c"):
        // this year's so far, plus earlier years that were never closed. Closing vouchers are
        // counted here, so a closed year contributes 0 (its profit already sits in Capital).
        LocalDate fyStart = FinancialYears.startOf(asOf)
        BigDecimal currentPeriodProfit = unclosedProfit(all, fyStart, asOf)
        BigDecimal priorPeriodProfit   = unclosedProfit(all, BEGINNING, fyStart.minusDays(1))
        BigDecimal equityWithProfit = equityTotal + priorPeriodProfit + currentPeriodProfit

        BigDecimal imbalance = assetTotal - (liabilityTotal + equityWithProfit)
        return [
            asOf                : asOf,
            assets              : assets,
            liabilities         : liabilities,
            equity              : equity,
            assetTotal          : assetTotal,
            liabilityTotal      : liabilityTotal,
            equityTotal         : equityTotal,
            currentPeriodProfit : currentPeriodProfit,
            priorPeriodProfit   : priorPeriodProfit,
            netWorth            : equityWithProfit,
            imbalance           : imbalance
        ]
    }

    /**
     * P&L statement for a period. The same figures in two shapes:
     *   owner view      — sales − cost of goods sold = gross profit, + other income − running expenses = net profit
     *   trading account — opening stock + purchases − closing stock = that same cost of goods sold
     */
    @Transactional(readOnly = true)
    Map getProfitAndLoss(LocalDate from, LocalDate to) {
        def all = accountRepository.findAll().findAll { it.category != null }
        Map<Long, BigDecimal> signed = toMap(journalLineRepository.sumSignedBalancesExcludingClosing(from, to))
        def rowsOf = { AccountCategory category ->
            all.findAll { it.category == category }
               .collect { Account a -> [account: a, balance: normaliseToNaturalSide(category, money(signed[a.id])), group: LedgerGroup.of(a)] }
               .findAll { it.balance.signum() != 0 }
               .sort { -it.balance }
        }
        List incomes  = rowsOf(AccountCategory.INCOME)
        List expenses = rowsOf(AccountCategory.EXPENSE)

        BigDecimal incomeTotal  = total(incomes)
        BigDecimal expenseTotal = total(expenses)

        // "Purchases" holds what was not moved to Inventory, so it is a direct cost with COGS.
        List otherIncome       = incomes .findAll { it.group != LedgerGroup.SALES }
        List operatingExpenses = expenses.findAll { it.group == LedgerGroup.INDIRECT_EXPENSE }
        BigDecimal revenue     = incomeTotal - total(otherIncome)
        BigDecimal directCosts = expenseTotal - total(operatingExpenses)
        BigDecimal grossProfit = revenue - directCosts
        BigDecimal grossMarginPercent = revenue.signum() > 0 ?
            (grossProfit * 100.0G).divide(revenue, 2, RoundingMode.HALF_UP) : null

        Account inventory = all.find { LedgerGroup.of(it) == LedgerGroup.STOCK }
        BigDecimal openingStock = inventory == null ? 0.0G : money(
            (journalLineRepository.sumSignedBalance(inventory.id, BEGINNING, from.minusDays(1)) ?: 0.0G) +
            (journalLineRepository.sumOpeningStockEntered(inventory.id, from, to) ?: 0.0G))
        BigDecimal closingStock = inventory == null ? 0.0G :
            money(journalLineRepository.sumSignedBalance(inventory.id, BEGINNING, to))
        return [
            from         : from,
            to           : to,
            income       : incomes,
            expenses     : expenses,
            incomeTotal  : incomeTotal,
            expenseTotal : expenseTotal,
            netProfit    : incomeTotal - expenseTotal,
            revenue      : revenue,
            directCosts  : directCosts,
            grossProfit  : grossProfit,
            grossMarginPercent    : grossMarginPercent,
            otherIncome           : otherIncome,
            otherIncomeTotal      : total(otherIncome),
            operatingExpenses     : operatingExpenses,
            operatingExpenseTotal : total(operatingExpenses),
            openingStock : openingStock,
            purchases    : directCosts + closingStock - openingStock,
            closingStock : closingStock
        ]
    }

    /** Trial Balance — every active account with non-zero running balance. */
    @Transactional(readOnly = true)
    Map getTrialBalance(LocalDate asOf = LocalDate.now()) {
        Map<Long, BigDecimal> signed = signedBalances(BEGINNING, asOf)
        def rows = accountRepository.findAll()
            .findAll { it.category != null }
            .collect { Account a ->
                BigDecimal dr = money(signed[a.id])
                [ account: a,
                  group: LedgerGroup.of(a, dr),
                  dr: dr.signum() > 0 ? dr       : 0.0G,
                  cr: dr.signum() < 0 ? dr.abs() : 0.0G ]
            }
            .findAll { it.dr.signum() != 0 || it.cr.signum() != 0 }
            .sort { a, b -> a.group <=> b.group ?:
                            a.account.accountHolderName <=> b.account.accountHolderName }
        BigDecimal drTotal = rows.sum { it.dr } ?: 0.0G
        BigDecimal crTotal = rows.sum { it.cr } ?: 0.0G
        return [asOf: asOf, rows: rows, drTotal: drTotal, crTotal: crTotal,
                balanced: drTotal.compareTo(crTotal) == 0]
    }

    /** Day Book — every journal entry in a date range, newest first. */
    @Transactional(readOnly = true)
    List<JournalEntry> getDayBook(LocalDate from, LocalDate to) {
        return journalEntryRepository.findWithLinesBetween(from, to)
    }

    /** Total debit and credit over the day book's entries. */
    Map getDayBookTotals(List<JournalEntry> entries) {
        def lines = entries.collectMany { it.lines }
        return [dr: money(lines.sum { it.debit ?: 0.0G }), cr: money(lines.sum { it.credit ?: 0.0G })]
    }

    /** Cash-account opening balance, debits, credits and closing balance for a period. */
    @Transactional(readOnly = true)
    Map getCashBook(LocalDate from, LocalDate to) {
        def cashAccounts = accountRepository.findAll().findAll { it.type == AccountType.CASH }
        def lines = cashAccounts.collectMany { journalLineRepository.findForAccount(it.id, from, to) }
        BigDecimal opening = money(cashAccounts.sum {
            journalLineRepository.sumSignedBalance(it.id, BEGINNING, from.minusDays(1)) ?: 0.0G
        })
        BigDecimal dr = money(lines.sum { it.debit ?: 0.0G })
        BigDecimal cr = money(lines.sum { it.credit ?: 0.0G })
        return [opening: opening, dr: dr, cr: cr, closing: money(opening + dr - cr)]
    }

    /** Running ledger for one account — opening + each line in order with running balance. */
    @Transactional(readOnly = true)
    Map getAccountLedger(Long accountId, LocalDate from, LocalDate to) {
        Account a = accountRepository.findById(accountId).orElseThrow {
            new IllegalArgumentException("Account not found: ${accountId}")
        }
        def lines = journalLineRepository.findForAccount(accountId, from, to).reverse() // oldest first for running balance
        // force-load lazy references under session
        lines.each { it.journalEntry?.voucherType; it.account?.accountHolderName }
        // Opening = every journal line before `from`. Account.openingBalance is itself posted
        // as a journal line, so it must not be added again.
        BigDecimal running = journalLineRepository.sumSignedBalance(
            accountId, BEGINNING, from.minusDays(1)) ?: 0.0G
        BigDecimal openingNatural = normaliseToNaturalSide(a.category, running).setScale(2, RoundingMode.HALF_UP)
        List rows = lines.collect { l ->
            running += (l.debit ?: 0.0G) - (l.credit ?: 0.0G)
            [line: l, running: normaliseToNaturalSide(a.category, running).setScale(2, RoundingMode.HALF_UP)]
        }
        return [
            account        : a,
            openingNatural : openingNatural,
            rows           : rows,
            closingNatural : normaliseToNaturalSide(a.category, running).setScale(2, RoundingMode.HALF_UP),
            from           : from,
            to             : to
        ]
    }

    // ─── Internals ───────────────────────────────────────────────────────────

    private static BigDecimal money(def v) {
        ((v ?: 0.0G) as BigDecimal).setScale(2, RoundingMode.HALF_UP)
    }

    private static BigDecimal total(List rows) {
        money(rows.sum { it.balance })
    }

    // accountId → sum(Dr − Cr)
    private Map<Long, BigDecimal> signedBalances(LocalDate from, LocalDate to) {
        toMap(journalLineRepository.sumSignedBalances(from, to))
    }

    private static Map<Long, BigDecimal> toMap(List<Object[]> rows) {
        rows.collectEntries { Object[] r -> [(r[0] as Long): r[1] as BigDecimal] }
    }

    // Turn the raw signed sum (Dr − Cr) into the "natural" (positive) side for display.
    private BigDecimal normaliseToNaturalSide(AccountCategory c, BigDecimal signed) {
        (c == AccountCategory.ASSET || c == AccountCategory.EXPENSE) ? signed : signed.negate()
    }

    // Income − expense between dates, closing vouchers included: profit still sitting in I/E accounts.
    private BigDecimal unclosedProfit(List<Account> accounts, LocalDate from, LocalDate to) {
        if (to.isBefore(from)) return 0.0G
        Map<Long, BigDecimal> signed = signedBalances(from, to)
        return money(accounts.findAll { it.category in [AccountCategory.INCOME, AccountCategory.EXPENSE] }
                             .sum { Account a -> signed[a.id] ?: 0.0G }).negate()
    }
}
