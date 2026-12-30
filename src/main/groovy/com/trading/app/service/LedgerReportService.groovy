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
import groovy.transform.PackageScope
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

import java.math.RoundingMode
import java.time.LocalDate

/**
 * Reports computed over the double-entry ledger (journal_line).
 *
 * Replaces the party-balance-centric reports in AccountingReportService — those are
 * kept for backward compat during Phase 2 cutover but new UI reads from here.
 *
 * Sign convention follows standard accounting:
 *   ASSET / EXPENSE : natural debit  → balance = sum(Dr − Cr)
 *   LIABILITY / EQUITY / INCOME : natural credit → balance = sum(Cr − Dr)
 */
@Service
class LedgerReportService {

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
     * Each bucket is a list of [account, balance]. "imbalance" should be zero;
     * any non-zero value means a bug (unbalanced journal) and should be flagged.
     */
    @Transactional(readOnly = true)
    Map getBalanceSheet(LocalDate asOf = LocalDate.now()) {
        LocalDate from = LocalDate.of(1900, 1, 1)
        // Include inactive accounts too: a deactivated account with historical journal lines must still appear so TB stays balanced.
        def all = accountRepository.findAll().findAll { it.category != null }
        def bucket = all.groupBy { it.category }

        def rows = { List<Account> accs ->
            accs.collect { [account: it, balance: accountBalance(it, from, asOf)] }
                 .findAll { it.balance.signum() != 0 }
                 .sort { -it.balance }
        }
        List assets      = rows(bucket[AccountCategory.ASSET]     ?: [])
        List liabilities = rows(bucket[AccountCategory.LIABILITY] ?: [])
        List equity      = rows(bucket[AccountCategory.EQUITY]    ?: [])

        BigDecimal assetTotal     = assets     .sum { it.balance } ?: 0.0G
        BigDecimal liabilityTotal = liabilities.sum { it.balance } ?: 0.0G
        BigDecimal equityTotal    = equity     .sum { it.balance } ?: 0.0G

        // Profit not yet moved to Capital belongs to the owner too (Tally's "Profit & Loss A/c"):
        // this year's so far, plus earlier years that were never closed. Closing vouchers are
        // counted here, so a closed year contributes 0 (its profit already sits in Capital).
        LocalDate fyStart = FinancialYears.startOf(asOf)
        BigDecimal currentPeriodProfit = unclosedProfit(fyStart, asOf)
        BigDecimal priorPeriodProfit   = unclosedProfit(from, fyStart.minusDays(1))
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

    /** P&L statement for a period. */
    @Transactional(readOnly = true)
    Map getProfitAndLoss(LocalDate from, LocalDate to) {
        def all = accountRepository.findAll().findAll { it.category != null }
        def incomes  = all.findAll { it.category == AccountCategory.INCOME }
                          .collect { [account: it, balance: periodBalance(it, from, to)] }
                          .findAll { it.balance.signum() != 0 }
                          .sort { -it.balance }
        def expenses = all.findAll { it.category == AccountCategory.EXPENSE }
                          .collect { [account: it, balance: periodBalance(it, from, to)] }
                          .findAll { it.balance.signum() != 0 }
                          .sort { -it.balance }

        BigDecimal incomeTotal  = incomes .sum { it.balance } ?: 0.0G
        BigDecimal expenseTotal = expenses.sum { it.balance } ?: 0.0G
        BigDecimal netProfit    = incomeTotal - expenseTotal

        // Trading-account view. "Purchases" holds what was not moved to Inventory, so it is a direct cost with COGS.
        BigDecimal revenue     = incomes.findAll { it.account.isSystem && it.account.accountHolderName == 'Sales' }
                                        .sum { it.balance } ?: 0.0G
        BigDecimal directCosts = expenses.findAll { it.account.isSystem && it.account.accountHolderName in ['Cost of Goods Sold', 'Purchases'] }
                                         .sum { it.balance } ?: 0.0G
        BigDecimal grossProfit = (revenue - directCosts).setScale(2, RoundingMode.HALF_UP)
        BigDecimal grossMarginPercent = revenue.signum() > 0 ?
            (grossProfit * 100.0G).divide(revenue, 2, RoundingMode.HALF_UP) : null
        return [
            from         : from,
            to           : to,
            income       : incomes,
            expenses     : expenses,
            incomeTotal  : incomeTotal,
            expenseTotal : expenseTotal,
            netProfit    : netProfit,
            revenue      : revenue,
            grossProfit  : grossProfit,
            grossMarginPercent : grossMarginPercent
        ]
    }

    /** Trial Balance — every active account with non-zero running balance. */
    @Transactional(readOnly = true)
    Map getTrialBalance(LocalDate asOf = LocalDate.now()) {
        LocalDate from = LocalDate.of(1900, 1, 1)
        def rows = accountRepository.findAll()
            .findAll { it.category != null }
            .collect { Account a ->
                BigDecimal signed = journalLineRepository.sumSignedBalance(a.id, from, asOf) ?: 0.0G
                [ account: a,
                  dr: signed.signum() > 0 ? signed            : 0.0G,
                  cr: signed.signum() < 0 ? signed.abs()      : 0.0G ]
            }
            .findAll { it.dr.signum() != 0 || it.cr.signum() != 0 }
            .sort { a, b -> a.account.category <=> b.account.category ?:
                            a.account.accountHolderName <=> b.account.accountHolderName }
        BigDecimal drTotal = rows.sum { it.dr } ?: 0.0G
        BigDecimal crTotal = rows.sum { it.cr } ?: 0.0G
        return [asOf: asOf, rows: rows, drTotal: drTotal, crTotal: crTotal,
                balanced: drTotal.compareTo(crTotal) == 0]
    }

    /** Day Book — every journal entry in a date range, newest first. */
    @Transactional(readOnly = true)
    List<JournalEntry> getDayBook(LocalDate from, LocalDate to) {
        def entries = journalEntryRepository.findByEntryDateBetweenOrderByEntryDateDescIdDesc(from, to)
        // force-load lines + accounts under the open session (open-in-view is off)
        entries.each { e ->
            e.lines.each { l -> l.account?.accountHolderName }
        }
        return entries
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
            journalLineRepository.sumSignedBalance(it.id, LocalDate.of(1900, 1, 1), from.minusDays(1)) ?: 0.0G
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
            accountId, LocalDate.of(1900, 1, 1), from.minusDays(1)) ?: 0.0G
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

    // Opening balance is stored as a positive magnitude; sign depends on category.
    // ASSET/EXPENSE have debit opening → +1; LIABILITY/EQUITY/INCOME credit → −1 (so
    // signed = Dr−Cr arithmetic absorbs opening as a credit).
    private BigDecimal openingSign(AccountCategory c) {
        (c == AccountCategory.ASSET || c == AccountCategory.EXPENSE) ? 1.0G : -1.0G
    }

    // Turn the raw signed sum (Dr − Cr) into the "natural" (positive) side for display.
    private BigDecimal normaliseToNaturalSide(AccountCategory c, BigDecimal signed) {
        (c == AccountCategory.ASSET || c == AccountCategory.EXPENSE) ? signed : signed.negate()
    }

    // P&L figures exclude year-end closing vouchers (see sumSignedBalanceExcludingClosing).
    private BigDecimal periodBalance(Account a, LocalDate from, LocalDate to) {
        BigDecimal signed = journalLineRepository.sumSignedBalanceExcludingClosing(a.id, from, to) ?: 0.0G
        return normaliseToNaturalSide(a.category, signed).setScale(2, RoundingMode.HALF_UP)
    }

    // Income − expense between dates, closing vouchers included: profit still sitting in I/E accounts.
    private BigDecimal unclosedProfit(LocalDate from, LocalDate to) {
        if (to.isBefore(from)) return 0.0G
        def accounts = accountRepository.findAll().findAll {
            it.category == AccountCategory.INCOME || it.category == AccountCategory.EXPENSE
        }
        return (accounts.sum { Account a ->
            BigDecimal bal = accountBalance(a, from, to)
            a.category == AccountCategory.INCOME ? bal : bal.negate()
        } ?: 0.0G) as BigDecimal
    }
}
