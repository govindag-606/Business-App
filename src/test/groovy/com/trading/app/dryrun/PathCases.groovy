package com.trading.app.dryrun

import org.springframework.test.web.servlet.request.MockMvcRequestBuilders
import com.trading.app.dto.BillDraftDTO
import com.trading.app.entity.ledger.TransactionType
import org.springframework.mock.web.MockHttpSession

/** Parts K and L of docs/end-to-end-test-cases.txt: two ways to the same result, reports, search, export. */
class PathCases {

    static List<Closure> parts() { [{ twoWays(it) }, { oneFigure(it); reports(it) }] }

    private static void twoWays(DryRun app) { app.with {
        Long s = null, b = null, r = null
        def shop = { s = ok(party('Supplier', 'SUPPLIER')); b = ok(party('Buyer', 'BUYER')); r = ok(product('Rice', 5, 100, 50)) }
        same('EQ-01', { shop(); ok sell(b, r, 10, 80, paid: 300, from: bank) }, { shop(); ok pay(ok(sell(b, r, 10, 80)), 300, account: bank) })
        same('EQ-02', { shop(); ok pay(ok(sell(b, r, 10, 80)), 300) }, { shop(); def x = ok(sell(b, r, 10, 80)); ok receive(b, 300); ok useAdvance(x, 300) })
        same('EQ-03', { shop(); ok receive(b, 300); ok sell(b, r, 10, 80, from: 'ADVANCE', paid: 300) }, { shop(); ok receive(b, 300); ok useAdvance(ok(sell(b, r, 10, 80)), 300) })
        same('EQ-04', { shop(); ok edit(ok(sell(b, r, 10, 80, paid: 100)), initialAmount: 300) },
                      { shop(); def x = ok(sell(b, r, 10, 80, paid: 100)); ok deletePayment(x) { true }; ok pay(x, 300) })
        same('EQ-05', { shop(); ok buy(s, r, 10, 60, paid: 100, invoice: 'INV-7') }, { shop(); ok importBill(app, s, r, 10, 60, today, 100) })
        same('EQ-06', { ok account('SBI', 'BANK', 5000) }, { ok income('OWNER_CAPITAL', 5000, account: ok(account('SBI', 'BANK'))) }, false, 'money')
        same('EQ-07', { shop(); ok send("/parties/${b}/reconciliation/adjust", [variance: -250, reason: 'statement', accountId: cash]) }, { shop(); ok receive(b, 250) })
        same('EQ-08', { shop(); ok buy(s, r, 10, 60); ok sell(b, r, 10, 80) }, { shop(); 2.times { ok buy(s, r, 5, 60) }; 2.times { ok sell(b, r, 5, 80) } })
        def d = { int ago -> [today.minusDays(ago), yearStart].max() }
        same('EQ-12', { shop(); ok buy(s, r, 100, 60, date: d(9)); ok sell(b, r, 50, 90, date: d(6)); ok buy(s, r, 50, 80, date: d(3)); ok sell(b, r, 20, 90, date: d(1)) },
                      { shop(); ok buy(s, r, 50, 80, date: d(3)); ok buy(s, r, 100, 60, date: d(9)); ok sell(b, r, 20, 90, date: d(1)); ok sell(b, r, 50, 90, date: d(6)) }, true)
        def quick = { Map m -> sendJson('/products/api', [name: m.name, unit: m.unit ?: 'kg', gstRate: m.gst ?: 0, hsnCode: m.hsn ?: '1006']) }
        def form  = { Map m -> product(m.name as String, m.gst ?: 0, 0, 0, [unit: m.unit ?: 'kg', hsnCode: m.hsn ?: '1006']) }
        def sellOne = { Map made -> ok buy(ok(party('Supplier', 'SUPPLIER')), ok(made), 10, 33.33) }
        same('EQ-14', { sellOne(quick(name: 'Dal', gst: 18)) }, { sellOne(form(name: 'Dal', gst: 18)) })
        check('EQ-15') {
            ok form(name: 'Rice')
            [[name: ' '], [name: 'A'], [name: 'x' * 256], [name: 'Dal', gst: 150], [name: 'Dal', gst: -1], [name: 'Dal', unit: 'u' * 51], [name: 'Dal', hsn: '123456789'], [name: 'Rice']].each { bad ->
                no({ form(bad) }, "form: ${bad.toString().take(40)}"); no({ quick(bad) }, "quick add: ${bad.toString().take(40)}") }
        }
        check('EQ-13') {
            shop(); ok sell(b, r, 10, 80, paid: 100); ok receive(b, 200)
            [[600, 'they owe less'], [-50, 'they say we owe them'], [900, 'they owe more']].each { claimed, how ->
                def page = { page("/parties/${b}/reconciliation?claimedBalance=${claimed}").model.report }
                ok send("/parties/${b}/reconciliation/adjust", [variance: page().variance, reason: how, accountId: cash]); eq 0, page().variance, "left over when ${how}"
            }
        }
    } }

    static Map importBill(DryRun app, Long party, Long product, def qty, def rate, def date, def paid = 0, String type = 'PURCHASE') {
        app.send('/transactions/import-bill/dry/commit', [direction: type, verified: true, 'lines[0].take': true, 'lines[0].productId': product, 'lines[0].quantity': qty, 'lines[0].rate': rate,
                                                          invoiceNumber: 'INV-7', invoiceDate: date, paidAmount: paid], billDraft(type, party))
    }
    private static MockHttpSession billDraft(String type, Long party) {
        def session = new MockHttpSession()
        session.setAttribute('billDraft_dry', new BillDraftDTO(draftId: 'dry', direction: TransactionType.valueOf(type), partyId: party, lines: []))
        return session
    }

    /** A small firm with a bit of everything; returns the ids. */
    static Map busyFirm(DryRun app) { app.with {
        def ids = [b: ok(party('Ramesh Kirana', 'BUYER')), s: ok(party('Krishna Mills', 'SUPPLIER')), r: ok(product('Rice', 5, 100, 50))]
        ids.purchase = ok(buy(ids.s, ids.r, 100, 60, invoice: 'KM-77')); ids.sale = ok(sell(ids.b, ids.r, 50, 90, paid: 1000))
        ids.cashPayment = ok(receive(ids.b, 300, account: bank)); ids.expense = ok(expense('RENT', 400)); ids.income = ok(income('BANK_INTEREST', 75, account: bank))
        ids.transfer = ok(transfer(cash, bank, 100)); ids.asset = ok(asset('Scale', 500, account: bank)); ok takeLoan(5000); ok repayLoan(1000, 50)
        ids.note = ok(note('CREDIT', ids.sale, 90))
        return ids
    } }

    private static void oneFigure(DryRun app) { app.with {
        check('EQ-09') {
            busyFirm(app); def expected = profit(yearStart, today), span = "from=${yearStart}&to=${today}"
            eq expected, page('/').model.performance.find { it.period == 'year' }.pnl.netProfit, 'Dashboard'
            eq expected, page('/reports?period=year').model.pnl.netProfit, 'Business Summary'
            eq expected, page("/pnl?${span}").model.pnl.netProfit, 'Profit & Loss'
            eq expected, page("/pnl?${span}&view=detail").model.pnl.netProfit, 'Profit & Loss, accountant view'
            eq expected, page("/daily-ledger?fromDate=${yearStart}&toDate=${today}").model.ledger.journal.netProfit, 'Daily Ledger'
            eq expected, (page("/pnl/export?${span}").text =~ /Net (?:Profit|Loss),,(\S+)/)[0][1] as BigDecimal, 'CSV'
        }
        check('EQ-10') {
            def i = busyFirm(app); def receive = partyOf(i.b).currentBalance, pay = -partyOf(i.s).currentBalance
            ['/', '/reports?period=year'].each { def d = page(it).model.dues; eq receive, d.toReceiveTotal, "to receive on ${it}"; eq pay, d.toPayTotal, "to pay on ${it}" }
            def sheet = page('/balance-sheet').model.statement
            eq receive, sheet.own.find { it.label.startsWith('Customers') }?.amount, 'to receive on Balance Sheet'
            eq pay, sheet.owe.find { it.label.contains('suppliers') }?.amount, 'to pay on Balance Sheet'
        }
        check('EQ-11') {
            def s = ok(party('Supplier', 'SUPPLIER')), b = ok(party('Buyer', 'BUYER')), r = ok(product('Rice'))
            ok buy(s, r, 10, 10); ok sell(b, r, 5, 50); ok buy(s, r, 5, 20)
            eq book('Inventory'), page('/inventory').model.values().find { it instanceof Map && it.totalValue != null }?.totalValue ?: inventory.getProductWiseSummary().totalValue, 'Stock page vs Inventory ledger'
            eq book('Inventory'), page('/').model.totalStockValue, 'Dashboard vs Inventory ledger'
        }
    } }

    static final List<String> PAGES = ['/', '/reports', '/reports?period=week', '/reports?period=month', '/reports?period=quarter', '/reports?period=year', '/reports?period=custom',
        '/balance-sheet', '/balance-sheet?view=detail', '/pnl', '/pnl?view=detail', '/trial-balance', '/day-book', '/daily-ledger', '/parties', '/parties/new', '/products', '/products/new',
        '/inventory', '/transactions', '/transactions/new', '/cash-payments', '/cash-payments/new', '/accounts', '/accounts/new', '/expenses', '/expenses/new', '/income', '/income/new',
        '/assets', '/assets/new', '/loan-receive', '/loan-repay', '/credit-debit-notes', '/credit-debit-notes/new', '/settings', '/search?q=a']
    static final List<String> CSVS = ['/balance-sheet/export', '/pnl/export', '/trial-balance/export', '/day-book/export', '/daily-ledger/export', '/transactions/export']

    private static void opens(DryRun app, List<String> urls) {
        urls.each { url ->
            try {
                def p = app.page(url); app.expect(p.status == 200 && !p.text.contains('Something went wrong'), "${url} gave ${p.status}")
                def missing = (p.text =~ /onsubmit="return (\w+)\(/).collect { it[1] }.findAll { it != 'confirm' && !p.text.contains("function ${it}(") }
                app.expect missing.empty, "${url}: the form calls ${missing}, which is not on the page"
            }
            catch (Throwable t) { app.fail("${url} crashed: ${t.class.simpleName}: ${t.message?.take(150)}") }
        }
    }

    /** What was saved or refused is told by layout.html alone, so every page shows it, and shows it once. */
    private static void messageOnce(DryRun app, List<String> urls, MockHttpSession session = new MockHttpSession()) {
        urls.each { url -> ['success', 'error', 'warning'].each { kind ->
            String text = app.mvc.perform(MockMvcRequestBuilders.get(url).session(session).flashAttr(kind, 'ZQMSG')).andReturn().response.contentAsString
            int shown = text.count('ZQMSG')
            app.expect shown == 1, "${url} shows the ${kind} message ${shown} times"
            if (kind == 'success') (text =~ /(?:src|href)="(\/[^"?]+\.(?:js|css))/).collect { it[1] }.unique().each { file -> app.expect app.page(file as String).status == 200, "${url} loads ${file}, which is not there" }
        } }
    }

    private static void reports(DryRun app) { app.with {
        check('RP-01') {
            def i = busyFirm(app)
            Long owner = users.findByUsername(ownerLogin).get().id
            def urls = PAGES + ["/parties/${i.b}/summary", "/parties/${i.b}/history", "/parties/${i.b}/edit", "/parties/${i.b}/reconciliation", "/products/${i.r}/edit",
                "/transactions/${i.sale}/edit", "/transactions/${i.sale}/add-payment", "/transactions/${i.sale}/invoice", "/expenses/${i.expense}/edit", "/income/${i.income}/edit",
                "/assets/${i.asset}/edit", "/accounts/${bank}/edit", "/account-ledger/${bank}"]*.toString()
            opens(app, urls); messageOnce(app, urls.findAll { !it.endsWith('/invoice') } + ['/firm/users', '/firm/users/new', "/firm/users/${owner}/edit".toString(), '/me/change-password',
                '/backup', '/reconciliation', '/transactions/import-bill'])      // the invoice is a print page
            messageOnce(app, ['/transactions/import-bill/dry/review'], billDraft('SALE', i.b))
            com.trading.app.security.TenantContext.clear(); signIn('admin', ['ROLE_ADMIN'])
            messageOnce(app, ['/admin/firms', '/admin/firms/new', "/admin/firms/${firm}/users", "/admin/firms/${firm}/users/new", "/admin/firms/${firm}/users/${owner}/edit", "/admin/users/${owner}/change-password",
                '/admin/data', '/admin/accounting/reconciliation']*.toString()); useFirm(firm, ownerLogin)
        }
        check('RP-02') { opens(app, PAGES + CSVS) }
        check('RP-03') {
            busyFirm(app); opens(app, CSVS + ["/account-ledger/${bank}/export".toString()])
            def tb = (page('/trial-balance/export').text =~ /Grand Total,,,(\S+),(\S+)/)[0]; eq tb[1] as BigDecimal, tb[2] as BigDecimal, 'trial balance CSV'
            def bs = page('/balance-sheet/export').text; eq((bs =~ /Total Liabilities,,,(\S+)/)[0][1] as BigDecimal, (bs =~ /Total Assets,,,(\S+)/)[0][1] as BigDecimal, 'balance sheet CSV')
        }
        check('RP-04') {
            def b = ok(party('Buyer', 'BUYER')), r = ok(product('Rice', 0, 100, 50)), middle = today.minusDays(10)
            [today, middle, middle.minusDays(1), today.minusDays(20)].each { ok sell(b, r, 1, 80, date: it) }; ok expense('RENT', 7, date: middle.minusDays(1))
            eq profit(today.minusDays(20), today), profit(today.minusDays(20), middle.minusDays(1)) + profit(middle, today), 'two halves'
        }
        check('RP-05') {
            ["/pnl?from=${today}&to=${today.minusDays(9)}", "/day-book?from=${today}&to=${today.minusDays(9)}", "/account-ledger/${cash}?from=${today}&to=${today.minusDays(9)}", "/reports?period=custom&fromDate=${today}&toDate=${today.minusDays(9)}",
             '/pnl?from=abc', '/balance-sheet?asOf=2026-13-45', "/daily-ledger?fromDate=${today}&toDate=${today.minusDays(9)}"]*.toString()
                .each { def p = page(it); expect p.status < 500 && p.error, "${it} gave no message (${p.status})" }
        }
        check('RP-06') {
            busyFirm(app); ok expense('RENT', 7, date: yearStart, description: 'Shop rent of April')
            def old = page('/search?q=Shop%20rent%20of%20April').model.values().find { it instanceof List }; eq 1, old?.size(), 'found'; expect new java.sql.Date(old[0].date.time).toLocalDate() == yearStart, "expense shown with ${old[0].date}"
            [ramesh: 'Party', rice: 'Product', 'KM-77': 'Transaction', 'Dry run entry': 'Expense'].each { q, type ->
                def hits = page("/search?q=${URLEncoder.encode(q, 'UTF-8').replace('+', '%20')}").model.values().find { it instanceof List } ?: []
                expect hits.any { it.type == type }, "${type} not found for '${q}'"; opens(app, hits*.link) }
        }
        check('RP-15') {
            def b = ok(party('Buyer', 'BUYER', -700)), x = ok(sell(b, ok(product('Rice', 0, 10, 5)), 1, 100, paid: 40)); expect page('/expenses/new').model.form.expenseDate == today, 'a new expense has the date of today'; expect page('/parties/new').model.party.category.name() == 'INDIVIDUAL', 'a new party needs no GSTIN'
            expect page("/transactions/${x}/add-payment").text.contains('>Sale</span>'), 'the type on Add Payment'; expect page("/transactions/${x}/edit").text.contains("/transactions/${x}/invoice"), 'no way to print from the saved bill'
            def rows = page('/cash-payments').text; expect rows.contains('They owed us') && !rows.contains('>Paid</span>'), 'an opening balance is shown as money paid'
            ['/', '/login', '/transactions', "/transactions/${x}/invoice"].each { url -> def outside = (page(url).text =~ /(?:src|href)="(?:https?:)?\/\/[^"]+/).collect(); expect !outside, "${url} loads from the internet: ${outside}" }
        }
        check('RP-09') {
            ["Peter D'Souza", "x');alert(1);//", '"><b>bold'].each { name ->
                def b = ok(party(name, 'BUYER', -5)), r = ok(product("${name} rice", 0, 10, 5)); def x = ok(sell(b, r, 1, 9, paid: 1)); ok note('CREDIT', x, 2); ok receive(b, 1)
                (PAGES + ["/parties/${b}/summary", "/parties/${b}/history", "/transactions/${x}/edit", "/transactions/${x}/invoice"]*.toString()).each { url ->
                    def text = page(url).text
                    expect !(text =~ /\son\w+="[^"]*(alert\(1\)|D(&#39;|')Souza)/).find() && !text.contains('"><b>bold'), "${url} puts the name '${name}' into a script or tag" }
            }
        }
        check('RP-10') { busyFirm(app); def p = page("/transactions/export?toDate=${yearStart.plusYears(1).minusDays(1)}"); eq 200, p.status, 'list exported up to the end of the year'; expect p.text.contains('Ramesh'), 'bills missing' }
        check('RP-08') {
            def i = busyFirm(app); ok editExpense(i.expense, amount: 450, category: 'SALARY'); ok editIncome(i.income, amount: 80); ok edit(i.sale, rate: 95); ok send("/transfers/${i.transfer}/delete")
            ok send("/cash-payments/${i.cashPayment}/delete"); ok send("/expenses/${ok(expense('MISC', 70))}/delete")
            signIn('admin', ['ROLE_ADMIN']); page('/admin/accounting/reconciliation').model.rows.findAll { it.tenantId == firm }
                .each { expect !it.error && it.gap == 0 && it.amountGap == 0, "${it.source}: ${it.srcCount} records of ${it.srcAmount}, ${it.jrnCount} vouchers of ${it.jrnAmount}" }
        }
        check('RP-07') {
            ok sell(ok(party('=1+1', 'BUYER')), ok(product('Rice', 0, 10, 5)), 1, 9)
            expect !(page('/transactions/export').text =~ /(^|,)=1\+1/).find(), 'name would run as a formula'
        }
    } }
}
