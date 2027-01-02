package com.trading.app.dryrun

import com.trading.app.util.FinancialYears
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping

/** Cases of docs/end-to-end-test-cases.txt on taking things back: round-off, cancelled bills, returned goods, loan corrections, years before a closed one, buttons. */
class CorrectionCases {

    static List<Closure> parts(RequestMappingHandlerMapping routes) { [{ roundOff(it); openings(it) }, { cancelling(it) }, { returns(it) }, { loans(it); years(it) }, { buttons(it, routes) }] }

    private static java.time.LocalDate lastMonth(DryRun app) { app.today.withDayOfMonth(1).minusDays(3) }

    private static void roundOff(DryRun app) { app.with {
        Long s = null, b = null, r = null
        def shop = { s = ok(party('Supplier', 'SUPPLIER')); b = ok(party('Buyer', 'BUYER')); r = ok(product('Rice', 18, 100, 50)) }
        check('TX-22') {
            shop(); def x = ok(sell(b, r, 3, 33.33)); no({ pay(x, 118.01) }, 'more than the printed amount'); ok pay(x, 118); eq 0, due(x), 'due after paying the printed amount'; eq 0, net(b), 'party'
            eq(-0.01, book('Round Off'), 'round-off ledger'); eq(-99.99, book('Sales'), 'sales'); eq(-18, book('GST Output'), 'GST')
            def free = ok(product('Salt', 0, 10, 5)); eq 100, tx(ok(sell(b, free, 1, 100.40))).amount, 'rounded down'; eq 0.39, book('Round Off'), 'round-off ledger after both'
            eq 0.4, tx(ok(sell(b, free, 1, 0.40))).amount, 'a bill of 40 paise is not rounded away'; eq 117.99, tx(ok(buy(s, r, 3, 33.33))).amount, "the supplier's figure stays"
        }
        same('TX-23', { shop(); ok edit(ok(sell(b, r, 3, 33.33, paid: 118)), rate: 33.50, initialAmount: 50) }, { shop(); ok sell(b, r, 3, 33.50, paid: 50) })
        check('TX-24') {
            shop(); ok PathCases.importBill(app, b, r, 3, 33.33, today, 0, 'SALE'); def x = transactions.findAll()[0].id; eq 117.99, tx(x).amount, 'imported bill keeps its paise'
            ok edit(x, remarks: 'seen'); eq 117.99, tx(x).amount, 'after changing the remark'; ok edit(x, quantity: 4); eq 157, tx(x).amount, 'after a real change: 157.32 rounded'
        }
        check('RP-12') {
            shop(); def text = page("/transactions/${ok(sell(b, r, 3, 33.33))}/invoice").text, labels = ['ORIGINAL FOR RECIPIENT', 'DUPLICATE FOR TRANSPORTER', 'TRIPLICATE FOR SUPPLIER']
            expect labels.every { text.count(it) == 1 } && labels*.with { text.indexOf(it) } == labels*.with { text.indexOf(it) }.toSorted(), 'three copies, each with its own label, in order'
            eq 3, text.count('Round Off:'), 'round-off printed on each copy'; expect text.contains('99.99') && text.contains('118.00') && text.count('117.99') == 3, 'taxable 99.99, line 117.99 and total 118.00'
        }
        check('RP-14') {
            shop(); ok sell(b, r, 3, 66.66, paid: 236); def flow = statements.getMoneyFlow(yearStart, today); eq 236, flow.moneyIn.find { it.label.startsWith('Received') }.amount, 'received'; expect !flow.moneyOut, "money went out: ${flow.moneyOut}"
            ['/reports?period=year', '/pnl'].each { def text = page(it).text; expect text.contains('+ Round Off') && !text.contains('₹-'), "${it}: a gain of two paise must not be shown as an expense" }
        }
        check('RP-13') {
            shop(); ok PathCases.importBill(app, b, r, 3, 33.33, today, 0, 'SALE'); def x = transactions.findAll()[0].id, printed = { page("/transactions/${x}/invoice").model.invoice.totalAmountFormatted as BigDecimal }
            jdbc.update('UPDATE TRANSACTION SET ROUND_OFF = NULL WHERE ID = ?', x); eq 118, printed(), 'saved before the round-off was posted: printed as on the paper the customer has'
            jdbc.update('UPDATE TRANSACTION SET ROUND_OFF = 0 WHERE ID = ?', x); eq 117.99, printed(), 'imported bill'; ok pay(x, printed()); eq 0, due(x), 'due after paying what is printed'
        }
    } }

    private static void openings(DryRun app) { app.with {
        check('AC-10') {
            [ok(account('SBI', 'BANK', 5000)), ok(account('HDFC Loan', 'LIABILITY', 700))].each { expect journal.findBySourceRef("accountOpening:${it}" as String)*.entryDate == [yearStart], 'opening balance not on the first day of the year' }
            eq 4300, ledger.getBalanceSheet(yearStart).netWorth, 'net worth on the first day'
        }
        check('PR-10') {
            def s = ok(party('Supplier', 'SUPPLIER')), r = ok(product('Rice')), t = ok(product('Tea', 0, 10, 40)); ok buy(s, r, 10, 10); ok sell(ok(party('Buyer', 'BUYER')), r, 5, 50); ok buy(s, r, 5, 20)
            jdbc.update('UPDATE INVENTORY SET STOCK_VALUE = NULL, AVERAGE_PRICE = 99 WHERE FIRM_ID = ?', firm); inventory.fillEmptyStockValues()
            eq 550, inventory.getProductWiseSummary().totalValue, 'stock value worked out again: rice 150, tea 400'; expect inventories.findByStockValueIsNull().empty, 'a product is still without its value'
        }
        check('RP-11') {
            def s = ok(party('Supplier', 'SUPPLIER')), b = ok(party('Buyer', 'BUYER')), r = ok(product('Rice', 5, 100, 50)); def line = { String side, String start -> page('/balance-sheet').model.statement[side].find { it.label.startsWith(start) }?.amount }
            ok sell(b, r, 10, 80); eq 40, line('owe', 'GST'), 'GST to pay'; ok buy(s, r, 10, 60); eq 10, line('owe', 'GST'), 'collected 40 less paid 30'
            ok buy(s, r, 20, 60); eq 0, line('owe', 'GST'), 'nothing to pay'; eq 50, line('own', 'GST'), 'credit left: paid 90 less collected 40'
            expect page('/balance-sheet/export').text.contains('Duties & Taxes'), 'the CSV uses the Tally group'
        }
    } }

    private static void cancelling(DryRun app) { app.with {
        Long s = null, b = null, r = null
        def shop = { s = ok(party('Supplier', 'SUPPLIER')); b = ok(party('Buyer', 'BUYER')); r = ok(product('Rice', 5, 100, 50)) }
        def day = [date: lastMonth(app)]
        same('CA-01', { shop(); ok cancel(ok(sell(day, b, r, 3, 33.33))) }, { shop() }, true)
        same('CA-02', { shop(); def p = ok(buy(day, s, r, 100, 60)); ok sell(b, r, 20, 90); ok cancel(p) }, { shop(); ok sell(b, r, 20, 90) }, true)
        same('CA-03', { shop(); def x = ok(sell(b, r, 10, 80, paid: 100)); no({ cancel(x) }, 'bill with a payment'); ok deletePayment(x) { true }; ok cancel(x) }, { shop() })
        same('CA-04', { shop(); ok receive(b, 500); def x = ok(sell(b, r, 10, 80, from: 'ADVANCE', paid: 300)); no({ cancel(x) }, 'bill paid from the advance'); ok deletePayment(x) { true }; ok cancel(x) }, { shop(); ok receive(b, 500) })
        check('CA-05') {
            shop(); def x = ok(sell(b, r, 10, 80)), number = tx(x).fySequence; ok cancel(x); eq number, tx(x).fySequence, 'number kept'; eq number + 1, tx(ok(sell(b, r, 1, 80))).fySequence, 'next number'
            no({ cancel(x) }, 'cancelled twice'); no({ edit(x, rate: 90) }, 'edit'); no({ edit(x, remarks: 'x') }, 'remark'); no({ pay(x, 1) }, 'payment'); no({ note('CREDIT', x, 1) }, 'note')
            expect page('/transactions').text.contains('>Cancelled<'), 'not marked in the list'; expect page("/transactions/${x}/invoice").text.contains('CANCELLED'), 'not marked on the invoice'; expect page('/search?q=Buyer').text.contains('Cancelled'), 'not marked in the search'
            expect page("/transactions/${x}/edit").text.contains('This bill was cancelled'), 'not marked on its own page'; expect page('/transactions/export').text.readLines().any { it.endsWith('Yes') || it.endsWith('"Yes"') }, 'not marked in the CSV'
        }
        check('CA-06') {
            shop(); def noted = ok(sell(b, r, 10, 80)); ok note('CREDIT', noted, 84); no({ cancel(noted) }, 'bill with a note')
            def p = ok(buy(s, r, 10, 60)); ok sell(b, r, 95, 80); no({ cancel(p) }, 'purchase whose goods are sold'); no({ cancel(999999999L) }, 'a bill that does not exist')
        }
        check('CA-07') {
            shop(); ok PathCases.importBill(app, s, r, 10, 60, today); ok cancel(transactions.findAll()[0].id)
            ok PathCases.importBill(app, s, r, 10, 60, today), 'a cancelled bill must not count as a duplicate'; def told = null
            no({ told = PathCases.importBill(app, s, r, 10, 60, today) }, 'the same bill a second time'); expect told.msg?.contains('already saved'), "message: ${told.msg}"
        }
        check('CA-08') {
            def i = PathCases.busyFirm(app); ok cancel(ok(sell(i.b, i.r, 1, 90))); ok cancel(ok(buy(i.s, i.r, 1, 90))); signIn('admin', ['ROLE_ADMIN'])
            page('/admin/accounting/reconciliation').model.rows.findAll { it.tenantId == firm }.each { expect !it.error && it.gap == 0 && it.amountGap == 0, "${it.source}: ${it.srcCount} records of ${it.srcAmount}, ${it.jrnCount} vouchers of ${it.jrnAmount}" }
        }
    } }

    private static void returns(DryRun app) { app.with {
        Long s = null, b = null, r = null
        def shop = { def gst = 5 -> s = ok(party('Supplier', 'SUPPLIER')); b = ok(party('Buyer', 'BUYER')); r = ok(product('Rice', gst, 100, 50)) }
        // opening 100 at 50, so goods bought at 60 or 70 change the average
        same('CN-12', { shop(18); def x = ok(sell(b, r, 3, 33.33)); ok note('CREDIT', x, 50, qty: 1); ok note('CREDIT', x, 30.55); ok note('CREDIT', x, 37.45, qty: 2) }, { shop(18) })
        same('CN-13', { shop(); ok note('CREDIT', ok(sell(b, r, 10, 80)), 420, qty: 5) }, { shop(); ok sell(b, r, 5, 80) })
        same('CN-14', { shop(); ok note('DEBIT', ok(buy(s, r, 10, 60)), 315, qty: 5) }, { shop(); ok buy(s, r, 5, 60) })
        check('CN-15') {
            shop(); def x = ok(sell(b, r, 10, 80)), p = ok(buy(s, r, 10, 60)); no({ note('CREDIT', x, 840, qty: 10.01) }, 'more than was on the bill'); ok note('CREDIT', x, 84, qty: 6)
            no({ note('CREDIT', x, 84, qty: 5) }, 'more than is left after an earlier return'); no({ note('CREDIT', x, 84, qty: -1) }, 'negative'); no({ note('CREDIT', null, 84, qty: 1, party: b) }, 'goods returned without a bill')
            ok sell(b, r, 104, 80); no({ note('DEBIT', p, 210, qty: 3) }, 'more than is in stock'); ok note('DEBIT', p, 126, qty: 2); eq 0, stock(r), 'stock'
        }
        check('CN-16') { shop(); def x = ok(sell(b, r, 10, 80)), cost = book('Cost of Goods Sold'); ok note('CREDIT', x, 84); eq 90, stock(r), 'stock: only the price was lowered'; eq cost, book('Cost of Goods Sold'), 'cost' }
        check('CN-17') {
            shop(); def x = ok(sell(b, r, 10, 80)), other = ok(product('Salt', 0, 100, 5)); ok note('CREDIT', x, 420, qty: 5)
            no({ edit(x, productId: other) }, 'product of a bill with returned goods'); no({ edit(x, quantity: 4) }, 'quantity below what came back'); no({ edit(x, rate: 40, quantity: 5.5) }, 'amount below the note'); ok edit(x, rate: 90)
            eq 100 - 5, stock(r), 'stock'; eq 945 - 420, net(b), 'owed'
        }
        same('CN-18', { shop(); def p = ok(buy(s, r, 100, 60)), x = ok(sell(b, r, 20, 90)); ok note('CREDIT', x, 945, qty: 10); ok edit(p, rate: 70) },
                      { shop(); ok buy(s, r, 100, 70); def x = ok(sell(b, r, 20, 90)); ok note('CREDIT', x, 945, qty: 10) })
        check('CN-20') {      // the bill is corrected between its two notes
            shop(); def x = ok(sell(b, r, 10, 80)); ok note('CREDIT', x, 420); ok editProduct(r, [gstRate: 18]); ok edit(x, rate: 81); ok note('CREDIT', x, tx(x).amount - 420)
            def y = ok(sell(b, r, 3, 33.33)); ok note('CREDIT', y, 50); ok edit(y, rate: 33.5); ok note('CREDIT', y, tx(y).amount - 50)
            ['Sales', 'GST Output', 'Round Off'].each { eq 0, book(it), "left in ${it} though all was given back" }; eq 0, net(b), 'party'
        }
        check('CN-21') {      // section 34(2): GST can be taken back up to 30 November after the year of the bill
            shop(); def old = yearStart.minusYears(1).minusDays(1), x = ok(sell(b, r, 10, 80, date: old)), lastDay = java.time.LocalDate.of(old.year, 11, 30)
            def late = note('CREDIT', x, 84, date: lastDay.plusDays(1)); ok late; expect late.warning?.contains('4.00') as boolean, 'no warning a day after the limit'
            def inTime = note('CREDIT', x, 84, date: lastDay); ok inTime; expect !inTime.warning, 'warned on the last day'
            def plain = ok(product('Salt', 0, 100, 5)), noGst = note('CREDIT', ok(sell(b, plain, 1, 50, date: old)), 50); ok noGst; expect !noGst.warning, 'warned though the bill has no GST'
        }
        check('CN-22') {
            shop(); def before = yearStart.minusDays(1), x = ok(sell(b, r, 10, 80, date: before)), p = ok(buy(s, r, 10, 60, date: before))
            [before, before, today, today].each { ok note('CREDIT', x, 84, date: it); ok note('DEBIT', p, 63, date: it) }
            def numbers = notes.findAll().groupBy { it.financialYear }.collectEntries { y, all -> [y, all*.noteNumber.sort()] }; expect numbers.size() == 2, "years: ${numbers.keySet()}"
            numbers.each { y, all -> expect all == ['CN-0001', 'CN-0002', 'DN-0001', 'DN-0002'], "${y}: ${all}" }
        }
        check('CN-23') {      // the note came after the full payment, so the customer is ahead; the bill itself is still right
            shop()
            [[paid: 840], [:]].each { how ->
                def owed = net(b), x = ok(sell(how, b, r, 10, 80)); if (!how) ok pay(x, 840)
                ok note('CREDIT', x, 84); ok edit(x, remarks: 'Sent by tempo'); ok edit(x, rate: 90); no({ edit(x, rate: 70) }, 'amount below what is paid'); eq 945 - 840 - 84, net(b) - owed, 'owed'
            }
        }
        check('CN-19') { shop(); ok note('CREDIT', null, 50, party: b); eq 0, book('GST Output'), 'no bill, so no GST known'; eq(-50, net(b), 'we owe them') }
    } }

    private static void loans(DryRun app) { app.with {
        def newest = { loanEntries()[0].id as Long }, day = lastMonth(app)
        same('LN-08', { ok takeLoan(10000, date: day); ok takeLoan(4000, entry: newest(), account: cash, date: day.minusDays(1)) }, { ok takeLoan(4000, account: cash, date: day.minusDays(1)) }, true)
        same('LN-09', { ok takeLoan(10000, date: day); ok repayLoan(4000, 300, date: day); ok repayLoan(5000, 250, entry: newest(), account: cash, date: today) }, { ok takeLoan(10000, date: day); ok repayLoan(5000, 250, account: cash, date: today) }, true)
        same('LN-10', { ok takeLoan(10000, date: day); ok deleteLoanEntry(newest()) }, {})
        same('LN-11', { ok takeLoan(10000); ok repayLoan(0, 300); ok deleteLoanEntry(newest()); ok repayLoan(4000, 300); ok deleteLoanEntry(newest()) }, { ok takeLoan(10000) })
        check('LN-12') {
            ok takeLoan(10000); def taken = newest(); ok repayLoan(6000); def repaid = newest(); no({ takeLoan(5999, entry: taken) }, 'received lowered below what is repaid'); no({ deleteLoanEntry(taken) }, 'received deleted though repaid')
            def second = ok(account('Other Loan', 'LIABILITY')); no({ takeLoan(10000, entry: taken, loan: second) }, 'received moved to another loan though repaid'); no({ repayLoan(10001, 0, entry: repaid) }, 'repaid raised above what is owed')
            no({ repayLoan(1, 0, entry: taken) }, 'a receipt sent as a repayment'); no({ takeLoan(0, entry: taken) }, 'zero'); ok repayLoan(10000, 0, entry: repaid); eq 0, onPage(loan), 'owed'
            no({ repayLoan(5, 0, entry: repaid) }, 'an entry that was corrected meanwhile'); expect page("/loan-repay?entry=${newest()}").text.contains('value="10000.00"'), 'form not filled in'
        }
        check('LN-13') {
            ok takeLoan(10000); ok takeLoan(8000, entry: newest()); ok takeLoan(10000, entry: newest()); eq 10000, onPage(loan), 'corrected there and back'
            ok deleteLoanEntry(newest()); ok takeLoan(10000); eq 1, loanEntries().size(), 'entries shown'; eq 10000, onPage(loan), 'deleted and entered again'
        }
    } }

    private static void years(DryRun app) { app.with {
        String last = FinancialYears.labelOf(lastYear)
        def close = { String year = last -> send('/settings/close-fy', [financialYear: year]) }
        def older = lastYear.minusYears(1)
        check('FY-14') {
            def b = ok(party('Buyer', 'BUYER')), r = ok(product('Rice', 0, 100, 50)); ok expense('RENT', 10, date: lastYear); ok close(); def worth = ledger.getBalanceSheet(lastYear).netWorth
            [older, older.minusYears(5)].each { d ->
                no({ asset('Scale', 600, date: d) }, "asset of ${d}"); no({ expense('RENT', 10, date: d) }, "expense of ${d}"); no({ income('MISC', 10, date: d) }, "income of ${d}"); no({ sell(b, r, 1, 80, date: d) }, "sale of ${d}")
                no({ receive(b, 10, date: d) }, "receipt of ${d}"); no({ transfer(cash, bank, 1, date: d) }, "transfer of ${d}"); no({ takeLoan(10, date: d) }, "loan of ${d}"); no({ party("Late ${d}", 'BUYER', 100, [openingBalanceDate: d]) }, "party opening of ${d}")
            }
            no({ close(FinancialYears.labelOf(older)) }, 'the year before it is locked with it'); eq worth, ledger.getBalanceSheet(lastYear).netWorth, 'net worth of the closed year'
        }
        check('FY-15') {
            def b = ok(party('Buyer', 'BUYER')), r = ok(product('Rice', 18, 100, 50)); ok sell(b, r, 3, 33.33, date: lastYear); def worth = ledger.getBalanceSheet(today).netWorth, was = profit(FinancialYears.startOf(last), FinancialYears.endOf(last))
            ok close(); eq worth, ledger.getBalanceSheet(today).netWorth, 'net worth'; eq 0, book('Round Off'), 'round-off in our favour moved to capital'; eq was, profit(FinancialYears.startOf(last), FinancialYears.endOf(last)), 'profit of the closed year'
        }
        check('FY-16') {      // goods of a closed year's bill come back now
            def b = ok(party('Buyer', 'BUYER')), s = ok(party('Supplier', 'SUPPLIER')), r = ok(product('Rice', 5)); def p = ok(buy(s, r, 100, 50, date: lastYear)), x = ok(sell(b, r, 40, 80, date: lastYear)); ok close()
            def was = profit(FinancialYears.startOf(last), FinancialYears.endOf(last)); ok note('CREDIT', x, 840, qty: 10); eq(-300, profit(yearStart, today), 'this year: 800 given back, goods worth 500 returned')
            ok note('DEBIT', p, 262.5, qty: 5); eq 65, stock(r), 'stock'; eq 65 * 50, book('Inventory'), 'stock value'; eq was, profit(FinancialYears.startOf(last), FinancialYears.endOf(last)), 'profit of the closed year'
        }
    } }

    // Opens the pages as each role and compares every button with the rule of the address it sends to.
    private static void buttons(DryRun app, RequestMappingHandlerMapping routes) { app.with {
        check('SC-17') {
            def writes = YearAccessCases.writeRoutes(routes), i = PathCases.busyFirm(app), entry = loanEntries()[0].id
            def pages = PathCases.PAGES + ["/parties/${i.b}/summary", "/parties/${i.b}/history", "/parties/${i.b}/reconciliation?claimedBalance=5", "/transactions/${i.sale}/edit", "/account-ledger/${bank}", '/reconciliation', '/reconciliation/import', "/expenses/${i.expense}/edit", "/income/${i.income}/edit", "/assets/${i.asset}/edit", "/parties/${i.b}/edit", "/products/${i.r}/edit", "/accounts/${bank}/edit", "/transactions/${i.sale}/add-payment"]*.toString()
            def seen = [] as Set
            def look = { String who, List<String> roles, Closure<Boolean> hiddenLink ->
                signIn(ownerLogin, roles)
                pages.each { url ->
                    def text = page(url).text
                    (text =~ /(?is)<form\b.*?<\/form>/).collect { it as String }.findAll { form ->
                        def id = (form =~ /^<form[^>]*\bid="([^"]*)"/); form =~ /(?i)^<form[^>]*method="post"/ && (form =~ /<button(?![^>]*type="button")/ || (id && text.contains("form=\"${id[0][1]}\"")))
                    }.each { form ->
                        String action = (((form =~ /^<form[^>]*?\saction="([^"]*)"/) ?: [[0, url]])[0][1] as String).split(/\?/)[0]
                        def route = writes.find { pattern, rule -> action ==~ pattern.replaceAll(/\{[^}]+}/, '[^/]+') }
                        if (route) { seen << route.key; expect YearAccessCases.openTo(app, roles, route.key, route.value), "${who} sees a button for ${action} on ${url}" }
                        else if (action != '/logout' && !action.endsWith('/change-password')) fail("no such address: ${action} on ${url}")
                    }
                    (text =~ /(?:href|onclick)="([^"]*)"/).collect { it[1] as String }.unique().findAll(hiddenLink).each { fail("${who} sees ${it} on ${url}") }
                }
            }
            def entering = { String link -> link =~ '(/new|/add-payment|/import-bill|/loan-receive|/loan-repay|deletePayment)' || (link =~ '/edit$' && !(link =~ '^/transactions/')) }
            look('a viewer', ['ROLE_FIRM_VIEWER'], entering)
            look('an editor', ['ROLE_FIRM_VIEWER', 'ROLE_FIRM_EDITOR']) { String link -> link.contains('deletePayment') }
            seen.clear(); look('the owner', FULL_ACCESS) { false }
            ['/expenses/{id}/delete', '/income/{id}/delete', '/cash-payments/{id}/delete', '/transfers/{transferId}/delete', '/assets/{id}/delete', '/products/{id}/delete', '/accounts/{id}/deactivate', '/transactions/{id}/cancel', '/loans/{entry}/delete']
                .each { expect it in seen, "the owner does not find ${it}" }
            // owner's rule: what belongs to a closed year keeps its buttons, and says why when used
            def e = ok(expense('RENT', 30, date: lastYear)); ok send('/settings/close-fy', [financialYear: FinancialYears.labelOf(lastYear)]); expect page('/expenses').text.contains("/expenses/${e}/delete"), 'button of a closed year is gone'; no({ send("/expenses/${e}/delete") }, 'closed')
        }
    } }
}
