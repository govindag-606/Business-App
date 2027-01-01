package com.trading.app.dryrun

import com.trading.app.entity.ledger.PaymentMode
import com.trading.app.util.FinancialYears

/** Part O: one firm, two years, every kind of entry; books checked after each step, final figures worked out by hand. */
class StoryCase {

    static List<Closure> parts() { [{ story(it) }] }

    private static void story(DryRun app) { app.with {
        int n = 0
        def step = { String what, Closure body -> n++; def r = body.call(); verifyBooks("step ${n} (${what}): "); r }
        check('ST-01') {
            def d = { int plus -> lastYear.plusDays(plus) }, initial = { it.remarks == 'Initial payment' }
            step('bank opening') { ok editAccount(bank, [openingBalance: 100000]) }
            def rice = step('rice, 100 at 50 in stock') { ok product('Rice', 5, 100, 50) }, sugar = step('sugar') { ok product('Sugar') }
            def ram  = step('Ram owes 1,000')    { ok party('Ram', 'BUYER', -1000, [openingBalanceDate: d(0)]) }
            def mill = step('we owe Mill 2,000') { ok party('Mill', 'SUPPLIER', 2000, [openingBalanceDate: d(0)]) }
            def om   = step('Om, both ways')     { ok party('Om', 'BOTH') }
            // last year
            def p1 = step('buy rice 100 at 60, 2,000 paid') { ok buy(mill, rice, 100, 60, date: d(0), paid: 2000, from: bank) }
            def s1 = step('sell rice 50 at 100')   { ok sell(ram, rice, 50, 100, date: d(1)) }
            step('Ram pays 3,000')                 { ok receive(ram, 3000, date: d(2)) }
            step('2,000 advance used')             { ok useAdvance(s1, 2000) }
            step('rent 500')                       { ok expense('RENT', 500, date: d(3)) }
            step('owner takes 300')                { ok expense('OWNER_DRAWING', 300, date: d(3)) }
            step('last year closed')               { ok send('/settings/close-fy', [financialYear: FinancialYears.labelOf(lastYear)]) }
            eq 1750, profit(FinancialYears.startOf(lastYear), yearStart.minusDays(1)), 'profit of last year'
            // this year
            step('rest of the old bill collected') { ok pay(s1, 3250, account: bank) }
            def p2 = step('buy sugar 40 at 30')    { ok buy(om, sugar, 40, 30) }, s2 = step('sell sugar 10 at 50') { ok sell(om, sugar, 10, 50) }
            step('purchase corrected to 50')       { ok edit(p2, quantity: 50) }
            step('Om paid 1,500')                  { ok give(om, 1500, account: bank) }
            step('set against the purchase')       { ok useAdvance(p2, 1500) }
            step('taken back')                     { ok deletePayment(p2) { it.paymentMode == PaymentMode.ADVANCE } }
            step('set again')                      { ok useAdvance(p2, 1500) }
            def s3 = step('sell rice 20 at 110 less 200, 600 cash') { ok sell(ram, rice, 20, 110, discount: 200, paid: 600) }
            step('was 1,100 into bank')            { ok edit(s3, initialAmount: 1100, initialAccountId: bank) }
            step('400 more')                       { ok pay(s3, 400) }
            step('that 400 deleted')               { ok deletePayment(s3) { !initial(it) } }
            step('1 kg sugar returned')            { ok note('CREDIT', s2, 50) }
            step('loan 20,000')                    { ok takeLoan(20000) }
            step('EMI 5,000 + 200')                { ok repayLoan(5000, 200) }
            step('5,000 to cash')                  { ok transfer(bank, cash, 5000) }
            step('wrong transfer deleted')         { ok send("/transfers/${ok(transfer(bank, cash, 1000))}/delete") }
            step('salary')                         { ok expense('SALARY', 1000, account: bank) }
            step('tempo 900, corrected to 90')     { ok editExpense(ok(expense('TRANSPORT', 900)), amount: 90) }
            step('wrong expense deleted')          { ok send("/expenses/${ok(expense('MISC', 70))}/delete") }
            step('bank interest')                  { ok income('BANK_INTEREST', 150, account: bank) }
            step('owner adds 5,000')               { ok income('OWNER_CAPITAL', 5000, account: bank) }
            step('wrong income deleted')           { ok send("/income/${ok(income('MISC', 30))}/delete") }
            def van = step('scale bought 12,000')  { ok asset('Scale', 12000, account: bank) }
            step('cost corrected to 10,000')       { ok send("/assets/${van}", [name: 'Scale', cost: 10000, acquiredOn: today, depreciationRatePercent: 0, description: 'x']) }
            step('scale sold for 10,500')          { ok send("/assets/${van}/dispose", [disposedOn: today, proceeds: 10500, bankAccountId: bank]) }
            step('walk-in, rice 5 at 100')         { ok sell(null, rice, 5, 100, customer: 'Passer By', paid: 525) }
            step('Mill paid 6,300')                { ok give(mill, 6300, account: bank) }
            step("set against last year's bill")   { ok useAdvance(p1, 4300) }

            eq 7635, book(cash), 'cash'; eq 109000, book(bank), 'bank'; eq 15000, onPage(loan), 'loan'
            eq 1000, net(ram), 'Ram'; eq 450, net(om), 'Om'; eq 0, net(mill), 'Mill'
            eq 125, stock(rice), 'rice'; eq 40, stock(sugar), 'sugar'; eq 8075, book('Inventory'), 'stock value'
            eq 635, profit(yearStart, today), 'profit this year'; eq 111085, ledger.getBalanceSheet(today).netWorth, 'net worth'
        }
    } }
}
