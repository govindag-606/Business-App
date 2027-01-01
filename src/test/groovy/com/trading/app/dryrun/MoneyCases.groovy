package com.trading.app.dryrun

/** Parts G to J of docs/end-to-end-test-cases.txt: accounts, transfers, loans, expenses, income, assets, notes. */
class MoneyCases {

    static List<Closure> parts() { [{ accounts(it) }, { loans(it); assets(it) }, { bankStatement(it) }, { expensesAndIncome(it) }, { notes(it) }] }

    private static Long ledgerNamed(DryRun app, String name) { app.accounts.findAll().find { it.accountHolderName == name }.id }
    private static java.time.LocalDate lastMonth(DryRun app) { app.today.withDayOfMonth(1).minusDays(3) }

    private static void accounts(DryRun app) { app.with {
        check('AC-01') { def a = ok(account('SBI', 'BANK', 5000)); eq 5000, onPage(a), 'page'; eq 5000, book(a), 'ledger'; eq 0, profit(), 'profit' }
        check('AC-02') { def a = ok(account('HDFC Loan', 'LIABILITY', 5000)); eq 5000, onPage(a), 'page'; eq(-5000, book(a), 'ledger') }
        check('AC-03') {
            no({ account('Cash 2', 'CASH') }, 'second cash account'); ok account('SBI', 'BANK', 0, [accountNumber: '12345678'])
            no({ account('ICICI', 'BANK', 0, [accountNumber: '12345678']) }, 'repeated account number')
        }
        same('AC-04', { ok editAccount(ok(account('SBI', 'BANK', 5000)), [openingBalance: 700]) }, { ok account('SBI', 'BANK', 700) })
        check('AC-05') {
            def used = { String how, Closure use -> def a = ok(account("Bank ${how}", 'BANK', 5000)); use(a); no({ editAccount(a, [openingBalance: 1]) }, "opening changed after ${how}") }
            used('a receipt') { ok receive(ok(party('Buyer', 'BUYER')), 10, account: it) }
            used('a loan received') { ok takeLoan(1000, account: it) }
            used('an asset purchase') { ok asset('Scale', 100, account: it) }
            no({ editAccount(loan, [openingBalance: 1]) }, 'loan opening changed after borrowing')
        }
        same('AC-06', { ok editAccount(ok(account('HDFC', 'BANK', 5000)), [type: 'LIABILITY']) }, { ok account('HDFC', 'LIABILITY', 5000) })
        check('AC-07') { ok receive(ok(party('Buyer', 'BUYER')), 10, account: bank); no({ editAccount(bank, [type: 'LIABILITY']) }, 'used bank turned into a loan') }
        check('AC-08') {
            def a = ok(account('SBI', 'BANK', 5000)); no({ send("/accounts/${a}/deactivate") }, 'hide a bank holding 5,000')
            ok takeLoan(1000); no({ send("/accounts/${loan}/deactivate") }, 'hide a loan still owed')
        }
        check('AC-09') { def a = ok(account('SBI', 'BANK')); ok send("/accounts/${a}/deactivate"); expect !(a in accountService.getAllAccounts()*.id), 'must leave the lists' }
        def fund = { ok income('OWNER_CAPITAL', 1000, account: cash) }
        check('TR-01') { fund(); ok transfer(cash, bank, 400); eq 600, book(cash), 'cash'; eq 400, book(bank), 'bank'; eq 0, profit(), 'profit' }
        check('TR-02') { fund(); no({ transfer(cash, cash, 10) }, 'same account'); no({ transfer(cash, bank, 0) }, 'zero'); no({ transfer(cash, bank, -5) }, 'negative') }
        check('TR-03') { fund(); no({ transfer(cash, loan, 10) }, 'to a loan'); no({ transfer(cash, ledgerNamed(app, 'Sales'), 10) }, 'to the Sales ledger'); no({ transfer(loan, cash, 10) }, 'from a loan') }
        same('TR-04', { fund(); ok send("/transfers/${ok(transfer(cash, bank, 400))}/delete") }, { fund() })
        same('TR-05', { fund(); def a = ok(transfer(cash, bank, 400)), c = ok(transfer(cash, bank, 50)); ok send("/transfers/${a}/reconcile"); ok sendJson('/transfers/api/bulk-reconcile', [transferIds: [a, c]]); ok send("/transfers/${c}/delete") },
                      { fund(); ok transfer(cash, bank, 400) })
    } }

    private static void loans(DryRun app) { app.with {
        check('LN-01') { ok takeLoan(10000); eq 10000, book(bank), 'bank'; eq 10000, onPage(loan), 'owed'; eq 0, profit(), 'profit' }
        check('LN-02') { ok takeLoan(10000); ok repayLoan(4000, 300); eq 6000, onPage(loan), 'owed'; eq 5700, book(bank), 'bank'; eq(-300, profit(), 'profit') }
        check('LN-03') { ok takeLoan(10000); ok repayLoan(0, 300); eq 10000, onPage(loan), 'owed'; eq(-300, profit(), 'profit') }
        check('LN-04') {
            ok takeLoan(10000); def other = ok(account('Other Loan', 'LIABILITY', 900))
            no({ repayLoan(100, 0, account: other) }, 'repaid out of another loan'); no({ repayLoan(100, 0, account: ledgerNamed(app, 'Sales')) }, 'repaid out of the Sales ledger')
            no({ takeLoan(100, account: other) }, 'received into another loan')
        }
        check('LN-05') {
            ok takeLoan(10000); no({ takeLoan(10000) }, 'same receipt twice'); no({ takeLoan('10000.00') }, 'same receipt typed 10000.00')
            ok repayLoan(1000); no({ repayLoan(1000) }, 'same repayment twice'); no({ repayLoan('1000.00', '0.00') }, 'same repayment typed 1000.00')
        }
        check('LN-06') { no({ takeLoan(0) }, 'zero'); no({ takeLoan(-5) }, 'negative'); ok takeLoan(100); no({ repayLoan(0) }, 'zero repayment'); no({ repayLoan(-5) }, 'negative repayment') }
        check('LN-07') { ok takeLoan(1000); no({ repayLoan(1000.01) }, 'more than is owed'); ok repayLoan(1000); eq 0, onPage(loan), 'owed' }
    } }

    private static void bankStatement(DryRun app) { app.with {
        Long b = null, r = null
        def paidBill = { b = ok(party('Buyer', 'BUYER')); r = ok(product('Rice', 0, 100, 50)); ok(sell(b, r, 10, 80, paid: 800, from: bank)) }
        // a statement with one line of 800 today; returns the id of the line it created
        def readStatement = { ok upload('/reconciliation/import', "date,description,amount\n${today},UPI,800.00\n".bytes); statementLines.findAll().max { it.id }?.id }
        def status = { Long line -> statementLines.findById(line).get().status.name() }
        same('BR-01', {
            paidBill(); def line = readStatement(); eq 1, statementLines.count(), 'lines read'; expect status(line) == 'MATCHED', "line of a paid bill is ${status(line)}"
            ok send("/reconciliation/${line}/unmatched", [reason: 'not ours']); ok send("/reconciliation/${line}/ambiguous", [reason: 'two']); ok send("/reconciliation/${line}/override", [reason: 'seen'])
            ok send("/reconciliation/${line}/match", [paymentId: tx(transactions.findAll().first().id).paymentHistory.first().id])
        }, { paidBill() })
        check('BR-02') {
            paidBill(); def line = readStatement(), other = ok(sell(b, r, 1, 80, paid: 80)), payment = tx(other).paymentHistory.first().id
            no({ send("/reconciliation/${line}/match", [paymentId: payment]) }, "line matched to another bill's payment")
        }
        same('BR-03', { def x = paidBill(); def line = readStatement(); ok deletePayment(x) { true }; expect status(line) == 'PENDING', "line is ${status(line)} after its payment was deleted" },
                      { paidBill(); ok deletePayment(transactions.findAll().first().id) { true } })
        same('BR-04', { def x = paidBill(); def line = readStatement(); ok edit(x, initialAmount: 0); expect status(line) == 'PENDING', "line is ${status(line)} after its payment was removed" },
                      { b = ok(party('Buyer', 'BUYER')); r = ok(product('Rice', 0, 100, 50)); ok sell(b, r, 10, 80) })
        check('BR-05') { paidBill(); no({ upload('/reconciliation/import', "hello\nworld\n".bytes) }, 'a file that is no statement'); no({ upload('/reconciliation/import', "date,description,amount\nsoon,UPI,abc\n".bytes) }, 'nonsense date and amount') }
    } }

    private static void expensesAndIncome(DryRun app) { app.with {
        check('EX-01') {
            [TRANSPORT: 'Transport', RENT: 'Rent', SALARY: 'Salary', MISC: 'Misc Expenses', OWNER_DRAWING: 'Drawings A/c'].eachWithIndex { c, name, i ->
                ok expense(c, 100 + i); eq 100 + i, book(name), name }
            eq(-406, profit(), 'profit (drawing 104 left out)')
        }
        same('EX-02', { ok editExpense(ok(expense('RENT', 900)), amount: 90, category: 'SALARY', account: bank) }, { ok expense('SALARY', 90, account: bank) })
        same('EX-03', { ok editExpense(ok(expense('RENT', 900, date: lastMonth(app))), description: 'Shop rent') }, { ok expense('RENT', 900, date: lastMonth(app)) }, true)
        same('EX-04', { ok send("/expenses/${ok(expense('RENT', 900))}/delete") }, {})
        same('EX-07', { ok editExpense(ok(expense('RENT', 900, date: lastMonth(app))), date: today) }, { ok expense('RENT', 900, date: today) }, true)
        // amount and date changed: together, amount first, date first
        def date = [date: today.minusDays(1)], both = date + [amount: 90], old = { ok expense('RENT', 900, date: lastMonth(app)) }, oldIncome = { ok income('MISC', 900, date: lastMonth(app)) }
        same('EX-08', { ok editExpense(both, old()) }, { def e = old(); ok editExpense(e, amount: 90); ok editExpense(date, e) }, true)
        same('EX-09', { ok editExpense(both, old()) }, { def e = old(); ok editExpense(date, e); ok editExpense(e, amount: 90) }, true)
        same('IN-07', { ok editIncome(both, oldIncome()) }, { def e = oldIncome(); ok editIncome(e, amount: 90); ok editIncome(date, e) }, true)
        same('IN-08', { ok editIncome(both, oldIncome()) }, { def e = oldIncome(); ok editIncome(date, e); ok editIncome(e, amount: 90) }, true)
        same('IN-06', { ok editIncome(ok(income('MISC', 900, date: lastMonth(app))), date: today) }, { ok income('MISC', 900, date: today) }, true)
        // until 2027-01-01 the corrected voucher was posted on the record's own date, not on the day of the correction
        def olderRule = { String ref, Closure move ->
            inTx { journal.save(journal.findBySourceRef(ref).max { it.id }.tap { entryDate = lastMonth(app) }) }
            ok move(); expect !journal.findBySourceRef(ref).any { it.entryDate != date.date }, "${ref} left a voucher on its old date"
            eq 0, profit(lastMonth(app), lastMonth(app)), 'the day it was moved away from'
        }
        check('EX-10') { def e = old(); ok editExpense(e, amount: 90); olderRule("expense:${e}" as String) { editExpense(date, e) } }
        check('IN-09') { def e = oldIncome(); ok editIncome(e, amount: 90); olderRule("income:${e}" as String) { editIncome(date, e) } }
        def sales = { ledgerNamed(app, 'Sales') }
        check('EX-05') {
            no({ expense('RENT', 10, account: loan) }, 'from a loan'); no({ expense('RENT', 10, account: sales()) }, 'from the Sales ledger'); def e = ok(expense('RENT', 10))
            no({ editExpense(e, account: loan) }, 'edited to a loan'); no({ editExpense(e, account: sales()) }, 'edited to the Sales ledger')
        }
        check('EX-06') {
            def e = ok(expense('RENT', 10))
            [[amount: 0], [amount: 10000001], [description: 'ab'], [date: today.plusDays(1)]].each { bad ->
                no({ expense(bad, 'RENT', bad.amount == null ? 10 : bad.amount) }, "create with ${bad}")
                no({ send("/expenses/${e}", [expenseDate: bad.date ?: today, category: 'RENT', amount: bad.amount == null ? 10 : bad.amount, description: bad.description ?: 'Rent', accountId: cash]) }, "edit with ${bad}")
            }
        }
        check('IN-01') {
            [OWNER_CAPITAL: 'Capital A/c', BANK_INTEREST: 'Interest Income', REFUND: null, ASSET_SALE: null, MISC: 'Other Income'].eachWithIndex { c, name, i ->
                ok income(c, 100 + i); if (name == 'Capital A/c' || name == 'Interest Income') eq(-(100 + i), book(name), name) }
            eq 410, profit(), 'profit (capital 100 left out)'
        }
        same('IN-02', { ok editIncome(ok(income('MISC', 900)), amount: 90, category: 'BANK_INTEREST', account: bank) }, { ok income('BANK_INTEREST', 90, account: bank) })
        same('IN-03', { ok editIncome(ok(income('MISC', 900, date: lastMonth(app))), description: 'Scrap sold') }, { ok income('MISC', 900, date: lastMonth(app)) }, true)
        same('IN-04', { ok send("/income/${ok(income('MISC', 900))}/delete") }, {})
        check('IN-05') {
            no({ income('MISC', 10, account: loan) }, 'into a loan'); no({ income('MISC', 10, account: sales()) }, 'into the Sales ledger'); def e = ok(income('MISC', 10))
            no({ editIncome(e, account: loan) }, 'edited to a loan'); no({ editIncome(e, account: sales()) }, 'edited to the Sales ledger')
        }
    } }

    private static void assets(DryRun app) { app.with {
        def sellAsset = { Long id, def proceeds, Long into = bank -> send("/assets/${id}/dispose", [disposedOn: today, proceeds: proceeds, bankAccountId: into]) }
        def halfYearAgo = today.minusMonths(6)
        check('AS-01') { ok asset('Scale', 1200, account: bank); eq(-1200, book(bank), 'bank'); eq 1200, book('Fixed Assets'), 'Fixed Assets'; eq 0, profit(), 'profit' }
        check('AS-02') { ok asset('Scale', 1200); eq(-1200, book('Capital A/c'), 'capital') }
        same('AS-03', { def a = ok(asset('Scale', 1200, account: bank)); ok send("/assets/${a}", [name: 'Scale', cost: 900, acquiredOn: today, depreciationRatePercent: 0, description: 'x']) }, { ok asset('Scale', 900, account: bank) })
        same('AS-04', { ok send("/assets/${ok(asset('Scale', 1200, account: bank))}/delete") }, {})
        check('AS-05') {
            ok asset('Van', 12000, account: bank, rate: 10, date: halfYearAgo); ok send('/assets/record-depreciation'); eq 100, book('Depreciation'), 'one month'
            ok send('/assets/record-depreciation'); eq 100, book('Depreciation'), 'second click'
        }
        check('AS-06') {
            [gain: 12500, loss: 9000, scrap: 0].each { how, proceeds ->
                def a = ok(asset("Van ${how}", 12000, account: bank, rate: 10, date: halfYearAgo)); ok sellAsset(a, proceeds); eq 0, book('Fixed Assets'), "left in Fixed Assets after ${how}" }
            eq 12500 + 9000 - 36000, profit(), 'total effect on profit'
        }
        check('AS-07') {
            def a = ok(asset('Van', 12000, account: bank)); ok sellAsset(a, 12000); no({ sellAsset(a, 5) }, 'sold twice')
            no({ send("/assets/${a}", [name: 'Van', cost: 5000, acquiredOn: today, depreciationRatePercent: 0, disposedOn: today, description: 'x']) }, 'cost changed after selling')
        }
        check('AS-08') {
            no({ asset('Van', 10, account: loan) }, 'bought from a loan'); no({ asset('Van', 10, account: ledgerNamed(app, 'Sales')) }, 'bought from the Sales ledger')
            def a = ok(asset('Van', 100, account: bank)); no({ sellAsset(a, 50, loan) }, 'sold into a loan'); no({ sellAsset(a, 50, ledgerNamed(app, 'Sales')) }, 'sold into the Sales ledger')
        }
    } }

    private static void notes(DryRun app) { app.with {
        Long s = null, b = null, r = null
        def shop = { def gst = 0 -> s = ok(party('Supplier', 'SUPPLIER')); b = ok(party('Buyer', 'BUYER')); r = ok(product('Rice', gst, 100, 50)) }
        def dues = { statements.getDues(statements.getBalanceSheet(today).bs) }
        check('CN-01') {
            shop(); ok note('CREDIT', ok(sell(b, r, 10, 80)), 200); eq 600, partyOf(b).currentBalance, 'Parties page'
            eq 600, partyService.getPartySummary(b).finalReceivable, 'Party Summary'; eq 600, dues().toReceiveTotal, 'Dashboard and Balance Sheet'
        }
        check('CN-02') {
            shop(); ok note('DEBIT', ok(buy(s, r, 10, 80)), 200); eq(-600, partyOf(s).currentBalance, 'Parties page')
            eq 600, partyService.getPartySummary(s).finalPayable, 'Party Summary'; eq 600, dues().toPayTotal, 'Dashboard and Balance Sheet'
        }
        check('CN-03') {
            shop(); def bought = ok(buy(s, r, 1, 80)), sold = ok(sell(b, r, 1, 80))
            no({ note('CREDIT', bought, 10) }, 'credit note on a purchase'); no({ note('DEBIT', sold, 10) }, 'debit note on a sale')
        }
        check('CN-04') { shop(); def x = ok(sell(b, r, 10, 80)); no({ note('CREDIT', x, 800.01) }, 'note above the bill'); ok note('CREDIT', x, 500); no({ note('CREDIT', x, 300.01) }, 'two notes above the bill') }
        check('CN-05') { shop(); def x = ok(sell(b, r, 10, 80)), other = ok(party('Other', 'BUYER')); no({ note('CREDIT', x, 10, party: other) }, "another party's bill") }
        check('CN-06') { shop(); def x = ok(sell(b, r, 10, 80)); ok note('CREDIT', x, 200); no({ pay(x, 800) }, 'full bill after a note of 200'); ok pay(x, 600) }
        ask('CN-07', 'Should a credit note also lower the GST collected?') { shop(5); ok note('CREDIT', ok(sell(b, r, 10, 80)), 210); eq(-30, book('GST Output'), 'GST collected: 40 less 10') }
        check('CN-08') { shop(); def x = ok(sell(b, r, 10, 80)); no({ note('CREDIT', x, 10, date: today.minusDays(1)) }, 'note dated before its bill') }
        check('CN-10') { shop(); def x = ok(sell(b, r, 10, 80, paid: 100)); ok note('CREDIT', x, 500); no({ edit(x, initialAmount: 301) }, 'payment raised above what is left after the note'); ok edit(x, initialAmount: 300); eq 0, tx(x).dueAmount, 'due' }
        check('CN-11') { shop(); def x = ok(sell(b, r, 10, 80, date: [today.minusDays(9), yearStart].max())); ok note('CREDIT', x, 10, date: today.minusDays(4)); no({ edit(x, transactionDate: today) }, 'bill moved after its note'); ok edit(x, transactionDate: today.minusDays(4)) }
        check('CN-09') { shop(); def x = ok(sell(b, r, 10, 80)); ok note('CREDIT', x, 500); no({ edit(x, quantity: 6) }, 'bill lowered below its note'); ok edit(x, quantity: 7); eq 60, due(x) - 500, 'due' }
    } }
}
