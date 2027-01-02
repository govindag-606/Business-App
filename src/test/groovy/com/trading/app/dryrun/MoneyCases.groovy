package com.trading.app.dryrun

import com.trading.app.util.FinancialYears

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
        def read = { String text, Long into = bank -> upload('/reconciliation/import', text.bytes, [accountId: into]) }
        def paid800 = { ok read("date,description,amount\n${today},UPI,800.00\n") }
        def shown = { Long of = bank -> page("/reconciliation?account=${of}").model.check }
        def counts = { Long of = bank -> def s = shown(of); [s.both, s.bankOnly, s.booksOnly, s.aside]*.size() }
        def shows = { List<Integer> expected, String what -> def c = counts(); expect c == expected, "${what}: in both, only bank, only books, aside = ${c}, not ${expected}" }
        def lineId = { statementLines.findAll().max { it.id }.id }
        same('BR-01', {
            paidBill(); paid800(); shows([1, 0, 0, 0], 'found by itself'); def line = lineId()
            ok send("/reconciliation/${line}/aside", [reason: 'not ours']); shows([0, 0, 1, 1], 'set aside')
            ok send("/reconciliation/${line}/match", [ref: shown().aside[0].choices[0].ref]); shows([1, 0, 0, 0], 'picked by hand')
            ok send("/reconciliation/${line}/aside"); ok send("/reconciliation/${line}/reopen"); shows([1, 0, 0, 0], 'looked for again')
        }, { paidBill() })
        check('BR-02') {
            paidBill(); ok sell(b, r, 1, 80, paid: 80, from: bank); ok expense('RENT', 800, account: bank)
            ok read("date,description,withdrawal,deposit\n${today},UPI,,800\n${today},NEFT,,800\n"); shows([1, 1, 2, 0], 'one of two'); def open = shown().bankOnly[0].line.id
            def refs = { String of -> journal.findAll().collect { it.sourceRef }.findAll { it?.startsWith(of) } }
            (refs('transaction:') + refs('expense:') + ['', 'payment:1']).each { ref -> no({ send("/reconciliation/${open}/match", [ref: ref]) }, "matched to ${ref}") }
            def firmA = firm, line = open; newFirm(); ['match', 'aside', 'reopen'].each { no({ send("/reconciliation/${line}/${it}", [ref: 'transaction:1']) }, "${it} by another firm") }
            eq 0, statementLines.count(), "lines of firm ${firmA} seen by another firm"
        }
        same('BR-03', { def x = paidBill(); paid800(); ok deletePayment(x) { true }; shows([0, 1, 0, 0], 'after its payment was deleted') },
                      { paidBill(); ok deletePayment(transactions.findAll().first().id) { true } })
        same('BR-04', { def x = paidBill(); paid800(); ok edit(x, initialAmount: 0); shows([0, 1, 0, 0], 'after its payment was removed') },
                      { b = ok(party('Buyer', 'BUYER')); r = ok(product('Rice', 0, 100, 50)); ok sell(b, r, 10, 80) })
        check('BR-05') {
            paidBill(); no({ read('hello\nworld\n') }, 'a file that is no statement'); no({ read('date,description,amount\nsoon,UPI,abc\n') }, 'nonsense date and amount')
            no({ read("date,description,amount\n${today},UPI,800\n", null) }, 'no account'); no({ read("date,description,amount\n${today},UPI,800\n", cash) }, 'the cash account'); eq 0, statementLines.count(), 'lines kept'
        }
        check('BR-06') {
            def day = { int ago -> today.minusDays(ago) }, at = { int ago -> day(ago).format(java.time.format.DateTimeFormatter.ofPattern('dd/MM/yy')) }
            b = ok(party('Buyer', 'BUYER')); def s = ok(party('Mill', 'SUPPLIER')); r = ok(product('Rice', 0, 100, 50)); def second = ok(account('Second Bank', 'BANK'))
            def sale = ok(sell(b, r, 10, 80, date: day(20))); ok pay(sale, 300, account: bank, date: day(12)); ok takeLoan(5000, date: day(19)); ok repayLoan(1000, 50, date: day(18)); ok asset('Scale', 700, account: bank, date: day(17))
            ok expense('RENT', 900, account: bank, date: day(16)); ok income('MISC', 40, account: bank, date: day(15)); ok transfer(bank, second, 200, date: day(14)); ok receive(b, 60, account: bank, date: day(13)); ok give(s, 70, account: bank, date: day(13))
            ok expense('RENT', 11, account: bank, date: day(11))
            ok read("""Statement of account,,,,,
Name,DEMO,,,,
Date,Narration,Chq./Ref.No.,Withdrawal Amt.,Deposit Amt.,Closing Balance
${at(19)},LOAN,1,,"5,000.00","5,000.00"
${at(17)},"EMI, LOAN",2,"1,050.00",,"3,950.00"
${at(17)},SCALE,3,700.00,,x
${at(15)},RENT,4,900.00,,x
${at(15)},COMMISSION,5,,40.00,x
${at(14)},TO SECOND,6,200.00,,x
${at(12)},UPI BUYER,7,,60.00,x
${at(12)},UPI MILL,8,70.00,,x
${at(9)},CHEQUE BUYER,9,,300.00,x
${at(9)},SMS CHARGES,10,17.70,,x
,Closing balance,,,,"2,462.30"
""")
            def s1 = shown(); shows([9, 1, 1, 0], 'of ten lines'); expect s1.bankOnly[0].line.description == 'SMS CHARGES', 'only in the bank'; eq(-11, s1.booksOnly[0].amount, 'only in the books'); eq 2462.30 + 17.70 - 11, book(bank), 'the books, as the page says'; eq book(bank), s1.balance, 'on the page'
            ok expense('MISC', 17.70, account: bank, date: day(9)); shows([10, 0, 1, 0], 'after the charge was entered'); expect counts(second) == [0, 0, 0, 0], 'the other bank has lines'
        }
        check('BR-07') {
            def e = ok(expense('RENT', 900, account: bank, date: today.minusDays(10))); ok read("date,description,amount\n${today.minusDays(10)},RENT,-9000\n${today},SALARY,-5\n"); shows([0, 2, 1, 0], 'typed wrong')
            ok editExpense(e, amount: 9000); shows([1, 1, 0, 0], 'corrected today, found on its own day'); ok send("/expenses/${e}/delete"); shows([0, 2, 0, 0], 'deleted')
        }
        check('BR-08') {
            def file = "date,description,amount\n${today.minusDays(1)},UPI,5\n${today.minusDays(1)},UPI,5\n"; ok read(file); ok read(file); eq 2, statementLines.count(), 'the same file twice'
            ok read(file + "${today},UPI,5\n"); eq 3, statementLines.count(), 'a longer file'; ok send('/reconciliation/remove-last', [accountId: bank]); eq 2, statementLines.count(), 'the last file taken out'
        }
        check('BR-09') {
            3.times { ok expense('RENT', 500, account: bank, date: today.minusDays(it)) }; ok read("date,description,amount\n${today.minusDays(2)},A,-500\n${today},B,-500\n")
            shows([2, 0, 1, 0], 'three equal entries, two lines'); expect shown().booksOnly[0].date == today.minusDays(1), 'the wrong one is left'
        }
        check('BR-11') {
            b = ok(party('Buyer', 'BUYER')); r = ok(product('Rice', 0, 100, 50)); def other = ok(party('Other', 'BUYER')), ids = [10, 5, 2].collect { ok sell(b, r, it, 100) }
            [1000, 500].eachWithIndex { paid, i -> ok pay(ids[i], paid, account: bank) }; ok receive(other, 200, account: bank); ok pay(ids[2], 200, account: bank, date: today)
            ok read("date,description,amount\n${today},ONE FOR TWO,1700\n"); shows([1, 0, 1, 0], 'one payment for three bills of a party'); expect shown().both[0].entries.size() == 3, 'entries of the payment'
            ok send("/reconciliation/${lineId()}/aside"); ok receive(other, 1500, account: bank); ok read("date,description,amount\n${today},TWO PARTIES,1900\n"); shows([0, 1, 5, 1], 'two parties are not guessed')
            def line = lineId(), parts = shown().bankOnly[0].parts; eq 5, parts.size(), 'offered to tick'; def refs = { List sums -> sums.collect { want -> parts.find { it.amount == want }.ref }.join(',') }
            no({ send("/reconciliation/${line}/match", [ref: refs([1000, 500])]) }, 'parts that come to another amount'); no({ send("/reconciliation/${line}/match") }, 'nothing ticked')
            ok send("/reconciliation/${line}/match", [ref: refs([1500, 200, 200].take(2)) + ',' + parts.findAll { it.amount == 200 }[1].ref]); shows([1, 0, 2, 1], 'ticked together'); byte[] zip = backup.exportFirmCsvBundle(firm)
            ok YearAccessCases.restore(app, zip, firm, ownerLogin); bank = accounts.findAll().find { it.accountHolderName == 'Main Bank' }.id; shows([1, 0, 2, 1], 'the ticked ones after a restore')
        }
        check('BR-12') {
            ok expense('RENT', 5, account: bank, date: today.minusDays(40)); ok expense('RENT', 6, account: bank, date: today.minusDays(20))
            [60, 41, 39, 2].each { ok read("date,description,amount\n${today.minusDays(it)},x,-1\n") }; expect shown().periods.size() == 3, "periods: ${shown().periods}"; expect shown().booksOnly*.amount == [-5.0G], 'a time nobody read is not complained about'; eq 1, shown().between, 'but told'; expect page("/reconciliation?account=${bank}").text.contains('which no statement covers'), 'on the page'
        }
        check('BR-10') {
            ok expense('RENT', 500, account: bank, date: today.minusDays(30)); ok read("date,description,amount\n${today.minusDays(30)},OPENING FEE,-1\n${today},CHEQUE,-500\n"); shows([0, 2, 1, 0], 'a late cheque is not guessed')
            def late = shown().bankOnly.find { it.line.description == 'CHEQUE' }; ok send("/reconciliation/${late.line.id}/match", [ref: late.choices[0].ref]); shows([1, 1, 0, 0], 'picked'); byte[] zip = backup.exportFirmCsvBundle(firm)
            ok YearAccessCases.restore(app, zip, firm, ownerLogin); bank = accounts.findAll().find { it.accountHolderName == 'Main Bank' }.id; shows([1, 1, 0, 0], 'the same after a restore')
        }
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
            ok asset('Van', 12000, account: bank, rate: 10, date: halfYearAgo); ok send('/assets/record-depreciation'); eq 700, book('Depreciation'), 'this month and the six before it'
            ok send('/assets/record-depreciation'); eq 700, book('Depreciation'), 'second click'; eq 100, profit(today.withDayOfMonth(1), today) * -1, 'this month'
            expect page('/assets').text.contains('/assets/record-depreciation'), 'the page has no button for it'
        }
        check('AS-09') {
            ok asset('Van', 12000, account: bank, rate: 10, date: yearStart.minusMonths(2)); ok send('/settings/close-fy', [financialYear: FinancialYears.labelOf(yearStart.minusDays(1))])
            ok send('/assets/record-depreciation'); eq 100 * (java.time.temporal.ChronoUnit.MONTHS.between(yearStart, today) + 1), book('Depreciation'), 'the closed year stays as it is'
            newFirm(); ok asset('Phone', 1200, account: bank, rate: 100, date: today.minusMonths(14)); ok send('/assets/record-depreciation'); eq 0, book('Fixed Assets'), 'not more than it cost'; eq 1200, book('Depreciation'), 'depreciation'
        }
        check('AS-06') {
            [gain: 12500, loss: 9000, scrap: 0].each { how, proceeds ->
                def a = ok(asset("Van ${how}", 12000, account: bank, rate: 10, date: halfYearAgo)); ok sellAsset(a, proceeds); eq 0, book('Fixed Assets'), "left in Fixed Assets after ${how}" }
            eq 12500 + 9000 - 36000, profit(), 'total effect on profit'
        }
        check('AS-07') {
            def a = ok(asset('Van', 12000, account: bank)); no({ send("/assets/${a}/dispose", [disposedOn: today.plusDays(9), proceeds: 12000, bankAccountId: bank]) }, 'sold on a day to come'); ok sellAsset(a, 12000); no({ sellAsset(a, 5) }, 'sold twice')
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
        check('CN-07') { shop(5); ok note('CREDIT', ok(sell(b, r, 10, 80)), 210); eq(-30, book('GST Output'), 'GST collected: 40 less 10'); eq(-600, book('Sales'), 'sales: 800 less 200') }
        check('CN-08') { shop(); def x = ok(sell(b, r, 10, 80)); no({ note('CREDIT', x, 10, date: today.minusDays(1)) }, 'note dated before its bill') }
        check('CN-10') { shop(); def x = ok(sell(b, r, 10, 80, paid: 100)); ok note('CREDIT', x, 500); no({ edit(x, initialAmount: 301) }, 'payment raised above what is left after the note'); ok edit(x, initialAmount: 300); eq 0, tx(x).dueAmount, 'due' }
        check('CN-11') { shop(); def x = ok(sell(b, r, 10, 80, date: [today.minusDays(9), yearStart].max())); ok note('CREDIT', x, 10, date: today.minusDays(4)); no({ edit(x, transactionDate: today) }, 'bill moved after its note'); ok edit(x, transactionDate: today.minusDays(4)) }
        check('CN-09') { shop(); def x = ok(sell(b, r, 10, 80)); ok note('CREDIT', x, 500); no({ edit(x, quantity: 6) }, 'bill lowered below its note'); ok edit(x, quantity: 7); eq 60, due(x) - 500, 'due' }
    } }
}
