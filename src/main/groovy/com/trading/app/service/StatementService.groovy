package com.trading.app.service

import com.trading.app.entity.account.Account
import com.trading.app.entity.account.AccountType
import com.trading.app.entity.ledger.JournalEntry
import com.trading.app.entity.ledger.JournalLine
import com.trading.app.util.LedgerGroup
import groovy.transform.PackageScope
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

import java.math.RoundingMode
import java.time.LocalDate

/**
 * Shapes the ledger figures of LedgerReportService for reading. It adds no numbers of its own, so the
 * owner's screens, the accountant's layout and the CSV exports cannot disagree.
 */
@Service
@Transactional(readOnly = true)
class StatementService {

    private static final Set<LedgerGroup> PARTY_MONEY = [
        LedgerGroup.SALES, LedgerGroup.PURCHASES, LedgerGroup.COST_OF_SALES, LedgerGroup.STOCK,
        LedgerGroup.SUNDRY_DEBTORS, LedgerGroup.SUNDRY_CREDITORS, LedgerGroup.CUSTOMER_ADVANCES,
        LedgerGroup.SUPPLIER_ADVANCES, LedgerGroup.DUTIES_AND_TAXES, LedgerGroup.GST_CREDIT
    ] as Set

    @PackageScope final LedgerReportService ledgerReportService

    StatementService(LedgerReportService ledgerReportService) {
        this.ledgerReportService = ledgerReportService
    }

    /**
     * bs               : LedgerReportService.getBalanceSheet
     * own / owe        : owner view, one plain-language line per kind [label, amount]
     * assetHeads / liabilityHeads : Tally layout [name, total, groups: [name, total, ledgers: [name, amount, accountId]]]
     */
    Map getBalanceSheet(LocalDate asOf) {
        Map bs = ledgerReportService.getBalanceSheet(asOf)

        List liabilityHeads = tallyHeads((bs.equity as List) + (bs.liabilities as List))
        List profitLines = [['Opening Balance', bs.priorPeriodProfit], ['Current Period', bs.currentPeriodProfit]]
            .findAll { it[1].signum() != 0 }
            .collect { [name: it[0], amount: it[1], accountId: null] }
        if (profitLines) {
            BigDecimal profit = bs.priorPeriodProfit + bs.currentPeriodProfit
            liabilityHeads << [name: 'Profit & Loss A/c', total: profit,
                               groups: [[name: 'Profit & Loss A/c', total: profit, ledgers: profitLines]]]
        }
        return [
            bs            : bs,
            own           : plainLines(bs.assets as List),
            owe           : plainLines(bs.liabilities as List),
            assetHeads    : tallyHeads(bs.assets as List),
            liabilityHeads: liabilityHeads
        ]
    }

    /** Who has to pay us and whom we have to pay, biggest first, from the same ledgers as the balance sheet. */
    Map getDues(Map bs) {
        def parties = { List rows, LedgerGroup group ->
            rows.findAll { it.group == group && it.account.partyId != null }
                .collect { [partyId: it.account.partyId, name: it.account.accountHolderName, amount: it.balance] }
        }
        return [
            toReceive      : parties(bs.assets as List, LedgerGroup.SUNDRY_DEBTORS),
            toPay          : parties(bs.liabilities as List, LedgerGroup.SUNDRY_CREDITORS),
            toReceiveTotal : groupTotal(bs.assets as List, LedgerGroup.SUNDRY_DEBTORS),
            toPayTotal     : groupTotal(bs.liabilities as List, LedgerGroup.SUNDRY_CREDITORS),
            advanceTaken   : groupTotal(bs.liabilities as List, LedgerGroup.CUSTOMER_ADVANCES),
            advanceGiven   : groupTotal(bs.assets as List, LedgerGroup.SUPPLIER_ADVANCES)
        ]
    }

    /** Cash and bank money that came in and went out, by reason. Opening + in − out = closing. */
    Map getMoneyFlow(LocalDate from, LocalDate to) {
        Map<String, BigDecimal> moneyIn = [:].withDefault { 0.0G }
        Map<String, BigDecimal> moneyOut = [:].withDefault { 0.0G }
        BigDecimal broughtIn = 0.0G

        ledgerReportService.getDayBook(from, to).each { JournalEntry entry ->
            BigDecimal moved = entry.lines.findAll { isMoney(it.account) }.sum { signed(it) } ?: 0.0G
            if (moved.signum() == 0) return      // no cash or bank involved, or a transfer between own accounts
            if (entry.sourceRef?.startsWith('accountOpening:')) {
                broughtIn += moved
                return
            }
            reasons(entry).each { String reason, BigDecimal amount ->
                if (reason in OUT_REASONS) moneyOut[reason] += -amount
                else                       moneyIn[reason]  += amount
            }
        }
        BigDecimal opening = money((moneyBalance(from.minusDays(1))) + broughtIn)
        BigDecimal totalIn  = money(moneyIn.values().sum())
        BigDecimal totalOut = money(moneyOut.values().sum())
        return [
            opening : opening,
            moneyIn : flowLines(moneyIn),
            moneyOut: flowLines(moneyOut),
            totalIn : totalIn,
            totalOut: totalOut,
            closing : opening + totalIn - totalOut
        ]
    }

    // ─── Internals ───────────────────────────────────────────────────────────

    private static final Set<String> OUT_REASONS = [
        'Paid to suppliers and other parties', 'Running expenses', 'Loans repaid',
        'Owner took money out', 'Machines and equipment bought'
    ] as Set

    // Splits the money of one voucher over the reasons on its other side. Dr = Cr, so the parts add up to the money moved.
    // A reversal is named like the voucher it undoes, so a deleted receipt lowers "received" instead of raising "paid".
    private static Map<String, BigDecimal> reasons(JournalEntry entry) {
        boolean undo = entry.sourceRef?.startsWith('reverse:')
        List<JournalLine> others = entry.lines.findAll { !isMoney(it.account) }
        // Selling an asset also posts a gain or loss line; the money is one thing, the sale price.
        if (others.any { LedgerGroup.of(it.account) == LedgerGroup.FIXED_ASSETS }) {
            BigDecimal amount = -(others.sum { signed(it) } as BigDecimal)
            return [((amount.signum() > 0) != undo ? 'Machines and equipment sold' : 'Machines and equipment bought'): amount]
        }
        return others.groupBy { kind(it.account) }.collectEntries { String kind, List<JournalLine> lines ->
            BigDecimal amount = -(lines.sum { signed(it) } as BigDecimal)
            [(label(kind, (amount.signum() > 0) != undo)): amount]
        }
    }

    private static String kind(Account account) {
        LedgerGroup group = LedgerGroup.of(account)
        // Paise rounded on a bill paid at once are part of what the customer handed over, not an expense.
        if (group in PARTY_MONEY || (account.isSystem && account.accountHolderName == 'Round Off')) return 'party'
        switch (group) {
            case LedgerGroup.CAPITAL:          return 'owner'
            case LedgerGroup.LOANS:            return 'loan'
            case LedgerGroup.INDIRECT_EXPENSE: return 'expense'
            default:                           return 'income'
        }
    }

    private static String label(String kind, boolean came) {
        switch (kind) {
            case 'party':   return came ? 'Received from customers and other parties' : 'Paid to suppliers and other parties'
            case 'owner':   return came ? 'Owner put money in' : 'Owner took money out'
            case 'loan':    return came ? 'Loans received' : 'Loans repaid'
            case 'expense': return 'Running expenses'
            default:        return 'Other income'
        }
    }

    private static List flowLines(Map<String, BigDecimal> byReason) {
        byReason.collect { [label: it.key, amount: money(it.value)] }
                .findAll { it.amount.signum() != 0 }
                .sort { -it.amount }
    }

    private BigDecimal moneyBalance(LocalDate asOf) {
        (ledgerReportService.getBalanceSheet(asOf).assets as List)
            .findAll { isMoney(it.account) }.sum { it.balance } ?: 0.0G
    }

    private static boolean isMoney(Account account) {
        account.type in [AccountType.CASH, AccountType.BANK]
    }

    private static BigDecimal signed(JournalLine line) {
        (line.debit ?: 0.0G) - (line.credit ?: 0.0G)
    }

    private static BigDecimal groupTotal(List rows, LedgerGroup group) {
        money(rows.findAll { it.group == group }.sum { it.balance })
    }

    private static List plainLines(List rows) {
        rows.groupBy { it.group }.sort { it.key }
            .collect { LedgerGroup group, List members -> [label: group.plainName, amount: money(members.sum { it.balance })] }
            .findAll { it.amount.signum() != 0 }
    }

    private static List tallyHeads(List rows) {
        rows.sort(false) { it.group }.groupBy { it.group.head }.collect { String head, List members ->
            [name  : head,
             total : money(members.sum { it.balance }),
             groups: members.groupBy { it.group.tallyName }.collect { String name, List ledgers ->
                 [name   : name,
                  total  : money(ledgers.sum { it.balance }),
                  ledgers: ledgers.collect { [name: it.account.accountHolderName, amount: it.balance, accountId: it.account.id] }]
             }]
        }
    }

    private static BigDecimal money(def v) {
        ((v ?: 0.0G) as BigDecimal).setScale(2, RoundingMode.HALF_UP)
    }
}
