package com.trading.app.util

import com.trading.app.entity.FirmSettings
import com.trading.app.entity.ledger.JournalEntry
import com.trading.app.entity.ledger.VoucherType

import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * Accounting statements as CSV for a CA or for Tally users: Tally group and column names, dates as
 * 1-Apr-2026, plain two-decimal amounts. Ledger amounts and group totals sit in separate columns.
 */
class StatementCsv {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern('d-MMM-yyyy', Locale.ENGLISH)
    private static final Map<VoucherType, String> VOUCHER_NAMES = [
        (VoucherType.SALE): 'Sales', (VoucherType.PURCHASE): 'Purchase', (VoucherType.RECEIPT): 'Receipt',
        (VoucherType.PAYMENT): 'Payment', (VoucherType.CONTRA): 'Contra', (VoucherType.JOURNAL): 'Journal',
        (VoucherType.CREDIT_NOTE): 'Credit Note', (VoucherType.DEBIT_NOTE): 'Debit Note'
    ]

    static String balanceSheet(FirmSettings firm, Map statement) {
        Map bs = statement.bs
        def sb = heading(firm, 'Balance Sheet', "As at ${date(bs.asOf)}")
        sb << CsvEscaper.row('Particulars', 'Ledger Amount (INR)', 'Group Total (INR)', 'Total (INR)')
        sb << CsvEscaper.row('LIABILITIES')
        heads(sb, statement.liabilityHeads as List)
        // Zero unless the books are broken; printed so that the two totals below always explain themselves.
        if (bs.imbalance.signum() != 0) sb << CsvEscaper.row('Difference in Opening Balances', null, null, bs.imbalance)
        sb << CsvEscaper.row('Total Liabilities', null, null, bs.liabilityTotal + bs.netWorth + bs.imbalance)
        sb << '\n' << CsvEscaper.row('ASSETS')
        heads(sb, statement.assetHeads as List)
        sb << CsvEscaper.row('Total Assets', null, null, bs.assetTotal)
        return sb.toString()
    }

    static String profitAndLoss(FirmSettings firm, Map pnl) {
        def sb = heading(firm, 'Trading and Profit & Loss Account', period(pnl.from, pnl.to))
        sb << CsvEscaper.row('Particulars', 'Ledger Amount (INR)', 'Group Total (INR)')
        sb << CsvEscaper.row('TRADING ACCOUNT')
        group(sb, LedgerGroup.SALES.tallyName, pnl.income.findAll { it.group == LedgerGroup.SALES }, pnl.revenue)
        sb << CsvEscaper.row('Opening Stock', null, pnl.openingStock)
        sb << CsvEscaper.row('Add: ' + LedgerGroup.PURCHASES.tallyName, null, pnl.purchases)
        sb << CsvEscaper.row('Less: Closing Stock', null, pnl.closingStock)
        sb << CsvEscaper.row('Cost of Goods Sold', null, pnl.directCosts)
        sb << CsvEscaper.row(pnl.grossProfit.signum() < 0 ? 'Gross Loss c/o' : 'Gross Profit c/o', null, pnl.grossProfit)
        sb << '\n' << CsvEscaper.row('PROFIT & LOSS ACCOUNT')
        sb << CsvEscaper.row(pnl.grossProfit.signum() < 0 ? 'Gross Loss b/f' : 'Gross Profit b/f', null, pnl.grossProfit)
        group(sb, LedgerGroup.INDIRECT_INCOME.tallyName, pnl.otherIncome, pnl.otherIncomeTotal)
        group(sb, LedgerGroup.INDIRECT_EXPENSE.tallyName, pnl.operatingExpenses, pnl.operatingExpenseTotal)
        sb << CsvEscaper.row(pnl.netProfit.signum() < 0 ? 'Net Loss' : 'Net Profit', null, pnl.netProfit)
        return sb.toString()
    }

    static String trialBalance(FirmSettings firm, Map tb) {
        def sb = heading(firm, 'Trial Balance', "As at ${date(tb.asOf)}")
        sb << CsvEscaper.row('Particulars', 'Group', 'Primary Group', 'Closing Balance Debit (INR)', 'Closing Balance Credit (INR)')
        tb.rows.each {
            sb << CsvEscaper.row(it.account.accountHolderName, it.group.tallyName, it.group.head, amount(it.dr), amount(it.cr))
        }
        sb << CsvEscaper.row('Grand Total', null, null, tb.drTotal, tb.crTotal)
        return sb.toString()
    }

    /** One row per ledger line, oldest first, with the voucher repeated so that the rows can be filtered and pivoted. */
    static String dayBook(FirmSettings firm, List<JournalEntry> entries, Map totals, LocalDate from, LocalDate to) {
        def sb = heading(firm, 'Day Book', period(from, to))
        sb << CsvEscaper.row('Date', 'Vch Type', 'Vch No.', 'Entry ID', 'Particulars', 'Debit Amount (INR)', 'Credit Amount (INR)', 'Narration')
        entries.reverse().each { JournalEntry e ->
            e.lines.each {
                sb << CsvEscaper.row(date(e.entryDate), VOUCHER_NAMES[e.voucherType], e.voucherNumber, e.id,
                                     it.account.accountHolderName, amount(it.debit), amount(it.credit), e.narration)
            }
        }
        sb << CsvEscaper.row('Total', null, null, null, null, totals.dr, totals.cr)
        return sb.toString()
    }

    static String accountLedger(FirmSettings firm, Map ledger) {
        def sb = heading(firm, "Ledger: ${ledger.account.accountHolderName}", period(ledger.from, ledger.to))
        sb << CsvEscaper.row('Date', 'Particulars', 'Vch Type', 'Vch No.', 'Debit (INR)', 'Credit (INR)', 'Balance (INR)')
        sb << CsvEscaper.row(date(ledger.from), 'Opening Balance', null, null, null, null, ledger.openingNatural)
        ledger.rows.each {
            def e = it.line.journalEntry
            sb << CsvEscaper.row(date(e.entryDate), e.narration, VOUCHER_NAMES[e.voucherType], e.voucherNumber,
                                 amount(it.line.debit), amount(it.line.credit), it.running)
        }
        sb << CsvEscaper.row(date(ledger.to), 'Closing Balance', null, null, null, null, ledger.closingNatural)
        return sb.toString()
    }

    // ─── Internals ───────────────────────────────────────────────────────────

    private static StringBuilder heading(FirmSettings firm, String title, String periodText) {
        def sb = new StringBuilder()
        sb << CsvEscaper.row(firm.firmName)
        if (firm.gstNumber) sb << CsvEscaper.row("GSTIN: ${firm.gstNumber}")
        sb << CsvEscaper.row(title) << CsvEscaper.row(periodText) << '\n'
        return sb
    }

    private static void heads(StringBuilder sb, List heads) {
        heads.each { head ->
            sb << CsvEscaper.row(head.name, null, null, head.total)
            head.groups.each { g ->
                if (g.name != head.name) sb << CsvEscaper.row('  ' + g.name, null, g.total)
                g.ledgers.each { sb << CsvEscaper.row('    ' + it.name, it.amount) }
            }
        }
    }

    private static void group(StringBuilder sb, String name, def rows, BigDecimal total) {
        sb << CsvEscaper.row(name, null, total)
        rows.each { sb << CsvEscaper.row('    ' + it.account.accountHolderName, it.balance) }
    }

    private static String period(LocalDate from, LocalDate to) { "${date(from)} to ${date(to)}" }

    private static String date(LocalDate d) { DATE.format(d) }

    private static BigDecimal amount(BigDecimal v) { v?.signum() ? v : null }
}
