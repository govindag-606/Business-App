package com.trading.app.dryrun

import com.trading.app.entity.ledger.PaymentMode
import com.trading.app.entity.account.AccountType
import com.trading.app.entity.ledger.NoteType
import com.trading.app.entity.ledger.TransactionType
import com.trading.app.entity.party.PartyType

import static com.trading.app.dryrun.DryRun.amount

/** Book checks B1–B9 of docs/end-to-end-test-cases.txt for the current firm; returns what is wrong. */
class BookChecks {

    private final DryRun app
    private final List<String> wrong = []

    BookChecks(DryRun app) { this.app = app }

    List<String> run() {
        app.inTx { vouchers(); bills(); accounts(); parties(); stock(); money() }
        return wrong
    }

    private void tie(String rule, def expected, def actual, String what) {
        if (amount(expected) != amount(actual)) wrong << ("${rule} ${what}: ${amount(expected)} vs ${amount(actual)}" as String)
    }

    private void vouchers() {
        def entries = app.journal.findAll()
        entries.each { e ->
            tie('B1', e.lines.sum { it.debit } ?: 0, e.lines.sum { it.credit } ?: 0, "voucher ${e.sourceRef} debit vs credit")
        }
        def tb = app.ledger.getTrialBalance(app.today)
        tie('B1', tb.drTotal, tb.crTotal, 'trial balance debit vs credit')
        tie('B1', 0, app.ledger.getBalanceSheet(app.today).imbalance, 'balance sheet off by')

        // B8: voucher ↔ record, both ways
        def payments = app.transactions.findAll().collectMany { it.paymentHistory as List }
        Map<String, Set> exists = [
            transaction: app.transactions.findAll()*.id, cogs: app.transactions.findAll()*.id, inventoryIn: app.transactions.findAll()*.id,
            advance: app.transactions.findAll().findAll { t -> t.paymentHistory.any { it.paymentMode == PaymentMode.ADVANCE } }*.id,
            payment: payments*.id, expense: app.expenses.findAll()*.id, income: app.incomes.findAll()*.id,
            accountTransfer: app.transfers.findAll()*.id, asset: app.assets.findAll()*.id, assetDispose: app.assets.findAll()*.id,
            assetDep: app.assets.findAll()*.id, openingStock: app.products.findAll()*.id, accountOpening: app.accounts.findAll()*.id,
            note: app.notes.findAll()*.id, stockReturn: app.notes.findAll().findAll { it.quantity > 0 }*.id, advanceNet: app.parties.findAll()*.id, cashPayment: app.cashPayments.findAll()*.id
        ].collectEntries { k, v -> [k, v as Set] }
        Set reversed = entries.findAll { it.sourceRef?.startsWith('reverse:entry:') }.collect { it.sourceRef.split(':')[2] as Long }
        entries.findAll { !(it.id in reversed) }.each { e ->
            def parts = (e.sourceRef ?: '').split(':')
            if (parts[0] in ['reverse', 'loanRepay', 'loanReceive', 'fyClose', 'fyDrawings', 'fyOpeningEquity']) return
            if (!exists.containsKey(parts[0]) || !((parts[1].isLong() ? parts[1] as Long : null) in exists[parts[0]]))
                wrong << ("B8 voucher without a record: ${e.sourceRef}" as String)
        }
        Set live = entries.findAll { !(it.id in reversed) }*.sourceRef
        Set cancelled = app.transactions.findAll().findAll { it.cancelledAt != null }*.id
        cancelled.each { id -> live.findAll { it in ["transaction:${id}", "inventoryIn:${id}", "cogs:${id}"]*.toString() }.each { wrong << ("B8 cancelled bill still has ${it}" as String) } }
        exists.transaction -= cancelled
        ['transaction', 'expense', 'income', 'accountTransfer', 'asset', 'note', 'cashPayment', 'advance'].each { kind ->
            exists[kind].each { if (!("${kind}:${it}".toString() in live)) wrong << ("B8 record without a voucher: ${kind}:${it}" as String) }
        }
    }

    private void bills() {
        BigDecimal sales = 0, rounding = 0, gstOut = 0, gstIn = 0
        app.transactions.findAll().each { t ->
            BigDecimal taxable = t.cancelledAt != null ? 0.0G : amount(t.quantity * t.rate - (t.discountAmount ?: 0))
            tie('B2', taxable + (t.gstAmount ?: 0) + (t.roundOff ?: 0), t.amount, "bill ${t.id} amount")
            BigDecimal paid = t.paymentHistory.sum { it.amount } ?: 0.0G
            tie('B2', paid, t.paidAmount, "bill ${t.id} paid")
            BigDecimal onNotes = app.notes.findByOriginalTransactionId(t.id).sum { it.amount } ?: 0.0G
            tie('B2', (t.amount - paid - onNotes).max(0.0G), t.dueAmount, "bill ${t.id} due")
            if (t.amount < onNotes) wrong << ("B2 bill ${t.id} has notes above its amount" as String)
            if (t.amount < paid) wrong << ("B2 bill ${t.id} paid more than its amount" as String)
            rounding += t.roundOff ?: 0
            if (t.type == TransactionType.SALE) { sales += taxable; gstOut += t.gstAmount ?: 0 } else gstIn += t.gstAmount ?: 0
        }
        def noted = { NoteType k, Closure part -> app.notes.findAll().findAll { it.noteType == k }.sum(0.0G, part) as BigDecimal }
        def inYears = { String name -> (app.journal.findAll().findAll { it.sourceRef?.startsWith('fyClose:') }.collectMany { it.lines as List }
            .findAll { it.account.accountHolderName == name }.sum { it.debit - it.credit } ?: 0.0G) as BigDecimal }        // taken out by year closes
        tie('B7', sales - noted(NoteType.CREDIT) { it.amount - it.gstAmount - it.roundOff }, -(app.book('Sales') - inYears('Sales')), 'sales vs bills less credit notes')
        tie('B7', gstOut - noted(NoteType.CREDIT) { it.gstAmount }, -app.book('GST Output'), 'GST collected vs bills less credit notes')
        tie('B7', gstIn - noted(NoteType.DEBIT) { it.gstAmount }, app.book('GST Input'), 'GST paid vs bills less debit notes')
        tie('B7', rounding - noted(NoteType.CREDIT) { it.roundOff }, -(app.book('Round Off') - inYears('Round Off')), 'round-off vs bills less credit notes')
    }

    private void accounts() {
        app.accounts.findAll().findAll { it.type in [AccountType.CASH, AccountType.BANK, AccountType.LIABILITY] }.each { a ->
            BigDecimal inBooks = app.book(a.id)
            tie('B3', a.type == AccountType.LIABILITY ? -inBooks : inBooks, app.accountService.computeBalance(a), "${a.accountHolderName} ledger vs Accounts page")
            if (a.active == false && inBooks != 0) wrong << ("B3 hidden account ${a.accountHolderName} still holds ${inBooks}" as String)
        }
    }

    private void parties() {
        BigDecimal customerAdvance = 0, supplierAdvance = 0
        app.parties.findAll().each { p ->
            BigDecimal received = p.advanceReceived ?: 0, given = p.advanceGiven ?: 0
            if (received < 0 || given < 0 || (received > 0 && given > 0))
                wrong << ("B5 ${p.name} has advance received ${received} and given ${given}" as String)
            BigDecimal dues = app.transactions.findByPartyId(p.id).sum { (it.type == TransactionType.SALE ? 1 : -1) * (it.amount - it.paidAmount) } ?: 0.0G
            dues += app.notes.findAll().findAll { it.party.id == p.id }.sum { (it.noteType == NoteType.CREDIT ? -1 : 1) * it.amount } ?: 0.0G
            tie('B4', dues, p.currentBalance, "${p.name} bills less notes vs Parties page")
            // Old dues of a buyer / supplier sit in their own ledger, true advances in the advance ledgers.
            BigDecimal own = app.accounts.findAll().findAll { it.partyId == p.id }.sum { app.book(it.id) } ?: 0.0G
            BigDecimal expected = dues
            if (p.type == PartyType.BUYER) expected += given else supplierAdvance += given
            if (p.type == PartyType.SUPPLIER) expected -= received else customerAdvance += received
            tie('B4', expected, own, "${p.name} Parties page vs ledger")
            def summary = app.partyService.getPartySummary(p.id)
            BigDecimal net = p.currentBalance - received + given
            tie('B4', net, summary.finalReceivable - summary.finalPayable, "${p.name} Parties page vs Party Summary")
            def history = app.partyService.getPartyLedger(p.id)
            tie('B4', net, history.entries ? history.entries.last().runningBalance : history.summary.openingBalance, "${p.name} Parties page vs last line of Party Ledger")
            tie('B4', net, history.summary.balance, "${p.name} Parties page vs Balance today on Party Ledger")
            tie('B4', net, history.summary.billsDue + history.summary.advance, "${p.name} Party Ledger: unpaid bills + advance vs balance")
            ledgerLines(p, history)
            tie('B4', net, app.reconciliation.getReconciliationReport(p.id).ourCalculatedBalance, "${p.name} Parties page vs Reconciliation")
        }
        tie('B5', customerAdvance, -app.book('Customer Advances'), 'advances from customers, parties vs ledger')
        tie('B5', supplierAdvance, app.book('Supplier Advances'), 'advances to suppliers, parties vs ledger')
    }

    /** Every line of a party's ledger has the date of the event (not of typing), in date order, and adds up line by line. */
    private void ledgerLines(def p, Map history) {
        def bills = app.transactions.findByPartyId(p.id), line = { date, sum -> "${date} ${amount(sum)}" as String }, sign = { it.type == TransactionType.SALE ? 1 : -1 }
        def expected = bills.collect { line(it.transactionDate.toLocalDate(), sign(it) * it.amount) }
        expected += bills.collectMany { b -> b.paymentHistory.collect { line(it.paymentDate, it.paymentMode == PaymentMode.ADVANCE ? 0 : -sign(b) * it.amount) } }
        expected += app.cashPayments.findAll().findAll { it.party.id == p.id && it.paymentMode != PaymentMode.OPENING }.collect { line(it.paymentDate, (it.type.name() == 'PAID' ? 1 : -1) * it.amount) }
        expected += app.notes.findAll().findAll { it.party.id == p.id }.collect { line(it.noteDate, (it.noteType == NoteType.CREDIT ? -1 : 1) * it.amount) }
        def shown = history.entries.collect { line(it.date, it.debit - it.credit) }
        if (shown.sort(false) != expected.sort(false)) wrong << ("B4 ${p.name} Party Ledger lines ${shown} vs records ${expected}" as String)
        if (history.entries*.date != history.entries*.date.sort(false)) wrong << ("B4 ${p.name} Party Ledger is not in date order" as String)
        BigDecimal sum = history.summary.openingBalance
        history.entries.each { sum += it.debit - it.credit; tie('B4', sum, it.runningBalance, "${p.name} Party Ledger, balance on ${it.date}") }
    }

    private void stock() {
        app.products.findAll().each { p ->
            def bills = app.transactions.findByProductId(p.id).findAll { it.cancelledAt == null }
            BigDecimal returned = bills.sum { b -> (b.type == TransactionType.SALE ? 1 : -1) * (app.notes.findByOriginalTransactionId(b.id).sum { it.quantity } ?: 0.0G) } ?: 0.0G
            BigDecimal moved = bills.sum { (it.type == TransactionType.SALE ? -1 : 1) * it.quantity } ?: 0.0G
            BigDecimal qty = (p.openingStock ?: 0) + moved + returned
            if (qty < 0) wrong << ("B6 stock of ${p.name} is negative: ${qty}" as String)
            tie('B6', qty, app.stock(p.id), "stock of ${p.name}, opening + bought - sold +/- returned vs Stock page")
        }
        tie('B6', app.book('Inventory'), app.inventory.getProductWiseSummary().totalValue, 'stock value, ledger vs Stock page')
    }

    private void money() {
        def flow = app.statements.getMoneyFlow(app.yearStart, app.today)
        tie('B9', flow.opening + flow.totalIn - flow.totalOut, flow.closing, 'money at start + in - out vs end')
        BigDecimal held = app.accounts.findAll().findAll { it.type in [AccountType.CASH, AccountType.BANK] }.sum { app.book(it.id) } ?: 0.0G
        tie('B9', held, flow.closing, 'cash and bank ledgers vs Business Summary')
    }
}
