package com.trading.app.dryrun

import com.trading.app.security.TenantContext
import com.trading.app.util.FinancialYears
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping

import java.util.concurrent.Callable
import java.util.zip.*
import java.util.concurrent.Executors

/** Parts M and N of docs/end-to-end-test-cases.txt: year close, rights, separate firms, two people at once. */
class YearAccessCases {

    static List<Closure> parts(RequestMappingHandlerMapping routes) { [{ yearClose(it) }, { rights(it, routes) }, { firms(it); staff(it) }, { wholeFirm(it); atOnce(it) }] }

    private static void yearClose(DryRun app) { app.with {
        String last = FinancialYears.labelOf(lastYear)
        def close = { String year = last -> send('/settings/close-fy', [financialYear: year]) }
        // one of everything, dated last year
        def oldBooks = {
            def i = [b: ok(party('Buyer', 'BUYER')), s: ok(party('Supplier', 'SUPPLIER')), r: ok(product('Rice', 5, 0, 0))]
            i.purchase = ok(buy(i.s, i.r, 100, 50, date: lastYear)); i.sale = ok(sell(i.b, i.r, 40, 80, date: lastYear, paid: 500))
            ok pay(i.sale, 100, date: lastYear); i.receipt = ok(receive(i.b, 200, date: lastYear)); i.expense = ok(expense('RENT', 300, date: lastYear))
            i.drawing = ok(expense('OWNER_DRAWING', 50, date: lastYear)); i.income = ok(income('MISC', 70, date: lastYear))
            i.transfer = ok(transfer(cash, bank, 10, date: lastYear)); i.asset = ok(asset('Scale', 600, account: bank, date: lastYear)); ok takeLoan(5000, date: lastYear); i.loanEntry = loanEntries()[0].id; i
        }
        check('FY-01') {
            oldBooks(); def worth = ledger.getBalanceSheet(today).netWorth, capital = book('Capital A/c'); ok close()
            eq worth, ledger.getBalanceSheet(today).netWorth, 'net worth'; eq capital - (40 * 30 - 300 + 70) + 50, book('Capital A/c'), 'capital'; eq 0, book('Drawings A/c'), 'drawings'
        }
        check('FY-02') { oldBooks(); ok close(); eq 970, profit(FinancialYears.startOf(last), FinancialYears.endOf(last)), 'closed year'; eq 0, profit(yearStart, today), 'new year' }
        check('FY-03') { oldBooks(); no({ close(FinancialYears.labelOf(today)) }, 'running year'); no({ close('2024-26') }, 'wrong label'); ok close(); no({ close() }, 'closed twice') }
        check('FY-04') {
            def i = oldBooks(); ok close(); def d = lastYear
            no({ buy(i.s, i.r, 1, 50, date: d) }, 'purchase'); no({ sell(i.b, i.r, 1, 80, date: d) }, 'sale'); no({ pay(i.sale, 10, date: d) }, 'payment on a bill')
            no({ PathCases.importBill(app, i.s, i.r, 1, 50, d) }, 'imported bill'); no({ receive(i.b, 10, date: d) }, 'cash payment'); no({ expense('RENT', 10, date: d) }, 'expense')
            no({ income('MISC', 10, date: d) }, 'income'); no({ transfer(cash, bank, 1, date: d) }, 'transfer'); no({ takeLoan(10, date: d) }, 'loan received'); no({ repayLoan(10, 0, date: d) }, 'loan repaid')
            no({ asset('Fan', 10, account: bank, date: d) }, 'asset'); no({ note('CREDIT', i.sale, 10, date: d) }, 'credit note'); no({ party('Late', 'BUYER', 100, [openingBalanceDate: d]) }, 'party opening')
        }
        check('FY-05') {
            def i = oldBooks(), first = { true }; ok close()
            no({ edit(i.sale, rate: 90) }, 'bill edit'); no({ cancel(i.sale) }, 'bill cancel'); no({ takeLoan(1, entry: i.loanEntry) }, 'loan entry edit'); no({ deleteLoanEntry(i.loanEntry) }, 'loan entry delete'); no({ deletePayment(i.sale, first) }, 'payment delete'); no({ send("/cash-payments/${i.receipt}/delete") }, 'cash payment delete')
            no({ editExpense(i.expense, amount: 1) }, 'expense edit'); no({ send("/expenses/${i.expense}/delete") }, 'expense delete'); no({ editIncome(i.income, amount: 1) }, 'income edit')
            no({ send("/income/${i.income}/delete") }, 'income delete'); no({ send("/transfers/${i.transfer}/delete") }, 'transfer delete'); no({ send("/assets/${i.asset}/delete") }, 'asset delete')
            no({ send("/assets/${i.asset}", [name: 'Scale', cost: 1, acquiredOn: lastYear, depreciationRatePercent: 0, description: 'x']) }, 'asset edit')
            takeLoan(70); no({ takeLoan(70, entry: loanEntries()[0].id, date: lastYear) }, 'loan entry moved into the closed year')
            def fresh = ok(expense('RENT', 5)); no({ editExpense(fresh, date: lastYear) }, 'expense moved into the closed year')
        }
        // stock that came in this year, or as opening stock, but was sold on a bill of last year
        check('FY-07') {
            def b = ok(party('Buyer', 'BUYER')), s = ok(party('Supplier', 'SUPPLIER')), r = ok(product('Rice')), q = ok(product('Sugar', 0, 100, 50))
            def early = ok(buy(s, r, 100, 50)), t = ok(product('Tea', 0, 10, 40)), mixed = ok(buy(s, t, 10, 60)); ok sell(b, t, 15, 80, date: lastYear); ok sell(b, r, 90, 80, date: lastYear); ok sell(b, q, 90, 80, date: lastYear); ok close(); def later = ok(buy(s, r, 10, 60))
            [[rate: 40], [rate: 60]].each { change -> no({ edit(change, early) }, "purchase sold in the closed year: ${change}") }
            [[openingStockRate: 40], [openingStockRate: 60]].each { change -> no({ editProduct(q, change) }, "opening stock sold in the closed year: ${change}") }
            no({ edit(mixed, quantity: 20) }, 'quantity that changes the average cost of the closed year')
            ok edit(later, rate: 70); ok edit(early, remarks: 'seen'); ok editProduct(q, [name: 'Sugar fine']); ok sell(b, r, 20, 90); eq 10 * 50 + 5 * 50, book('Inventory'), 'sugar and tea left'
        }
        check('FY-08') {
            def a = ok(account('SBI', 'BANK', 5000)); inTx { journal.save(journal.findBySourceRef("accountOpening:${a}" as String)[0].tap { entryDate = lastYear }) }      // opened last year
            def p = ok(party('Early', 'BUYER', -100, [openingBalanceDate: lastYear]))
            ok close(); no({ editAccount(a, [openingBalance: 1]) }, 'opening balance of a closed year'); no({ editParty(p, [openingBalance: -1]) }, 'party opening of a closed year')
        }
        // no sale, expense or income: only money in and a loan
        check('FY-09') {
            def b = ok(party('Buyer', 'BUYER')); def got = ok(receive(b, 200, date: lastYear)); ok takeLoan(1000, date: lastYear); ok party('Early', 'BUYER', -100, [openingBalanceDate: lastYear])
            ok close(); no({ close() }, 'closed twice'); no({ send("/cash-payments/${got}/delete") }, 'receipt of the closed year'); no({ receive(b, 10, date: lastYear) }, 'new receipt in the closed year')
            no({ close('2001-02') }, 'a year with nothing in it')
        }
        // each alone in the year: none of them moves profit, drawings or party openings, so no closing voucher is needed
        check('FY-10') {
            [receipt  : { ok receive(ok(party('Buyer', 'BUYER')), 200, date: lastYear) }, transfer: { ok transfer(cash, bank, 10, date: lastYear) }, asset: { ok asset('Scale', 600, account: bank, date: lastYear) },
             'opening': { def a = ok(account('SBI', 'BANK', 5000)); inTx { journal.save(journal.findBySourceRef("accountOpening:${a}" as String)[0].tap { entryDate = lastYear }) } }].each { what, enter ->
                newFirm(); enter(); def worth = ledger.getBalanceSheet(today).netWorth; ok close()
                no({ expense('RENT', 1, date: lastYear) }, "expense after closing a year with only a ${what}"); no({ close() }, "${what}: closed twice"); eq worth, ledger.getBalanceSheet(today).netWorth, "${what}: net worth"
            }
        }
        // sold last year, bought this year: an earlier purchase found later would change what was sold in the closed year
        check('FY-11') {
            def b = ok(party('Buyer', 'BUYER')), s = ok(party('Supplier', 'SUPPLIER')), r = ok(product('Rice')), early = [yearStart, today.minusDays(1)].max()
            def used = ok(buy(s, r, 100, 50)), old = ok(sell(b, r, 90, 80, date: lastYear)); ok close(); def before = profit(FinancialYears.startOf(last), FinancialYears.endOf(last))
            def same = { String when -> eq before, profit(FinancialYears.startOf(last), FinancialYears.endOf(last)), "profit of the closed year after ${when}" }
            def late = ok(buy(s, r, 95, 40, date: early)); same('a purchase dated before that stock'); eq 10 * 50 + 95 * 40, book('Inventory'), 'stock left'
            def out = ok(sell(b, r, 5, 90, date: early)); same('a sale dated before it'); eq((10 * 50 + 95 * 40) * 100 / 105, book('Inventory'), 'stock left after the sale')
            ok edit(late, rate: 41); same('correcting that purchase'); eq((10 * 50 + 95 * 41) * 100 / 105, book('Inventory'), 'stock left after the correction')
            ok note('CREDIT', old, 800, qty: 10); same('goods of the old sale came back'); ok note('DEBIT', late, 205, qty: 5); same('goods went back to the supplier')
            no({ edit(used, rate: 60) }, 'price of the stock the closed year sold'); no({ edit(used, quantity: 80) }, 'less of it'); no({ cancel(used) }, 'cancelling it')
            ok cancel(out); same('cancelling the sale')
        }
        // the older year sold stock that came in the year after it, and that year is closed as well
        check('FY-17') {
            def b = ok(party('Buyer', 'BUYER')), s = ok(party('Supplier', 'SUPPLIER')), r = ok(product('Rice')), older = lastYear.minusYears(1), label = FinancialYears.labelOf(older)
            def profits = { [label, last].collect { profit(FinancialYears.startOf(it), FinancialYears.endOf(it)) } }
            ok buy(s, r, 100, 50, date: lastYear); ok sell(b, r, 90, 80, date: older); ok close(label); def first = profits()[0]
            ok buy(s, r, 95, 40, date: lastYear.minusDays(1)); ok sell(b, r, 5, 90, date: lastYear.minusDays(1)); eq first, profits()[0], 'older year'; ok close(); def both = profits()
            ok buy(s, r, 20, 70); ok sell(b, r, 30, 90); expect profits() == both, "closed years made ${profits()}, before ${both}"; eq(((10 * 50 + 95 * 40) * 100 / 105 + 20 * 70) * 90 / 120, book('Inventory'), 'stock left')
        }
        // moved across 31 March when a correction still left the first voucher, reversed, in the old year
        check('FY-12') {
            def e = ok(expense('RENT', 100, date: yearStart)), ref = "expense:${e}" as String; ok editExpense(e, amount: 90)
            inTx { def v = journal.findBySourceRef(ref).sort { it.id }; v[0].entryDate = lastYear; v[1].entryDate = yearStart; journal.saveAll(v) }; ok close(); def before = profit(FinancialYears.startOf(last), FinancialYears.endOf(last))
            ok editExpense(e, date: yearStart.plusDays(1)); eq before, profit(FinancialYears.startOf(last), FinancialYears.endOf(last)), 'profit of the closed year'
            expect journal.findBySourceRef(ref)*.entryDate as Set == [lastYear, yearStart.plusDays(1)] as Set, "vouchers on ${journal.findBySourceRef(ref)*.entryDate}"
            years.clearClosedYearsCache(); ok expense('RENT', 1)
        }
        check('FY-13') {
            def older = lastYear.minusYears(1); ok expense('OWNER_DRAWING', 50, date: older); ok expense('RENT', 10, date: lastYear); no({ close() }, 'newer year first')
            ok close(FinancialYears.labelOf(older)); ok close(); eq 0, book('Drawings A/c'), 'drawings'; eq 60, book('Capital A/c'), 'capital (debit)'
        }
        check('FY-06') { def i = oldBooks(); ok close(); def left = due(i.sale); ok pay(i.sale, left); eq 0, due(i.sale), 'due'; eq 0, profit(yearStart, today), 'profit this year' }
    } }

    /** Every address that changes data, with the rule written on it. */
    static Map<String, String> writeRoutes(RequestMappingHandlerMapping routes) {
        routes.handlerMethods.findAll { info, m -> m.beanType.name.startsWith('com.trading') && info.methodsCondition.methods.any { it.name() != 'GET' } }
            .collectEntries { info, m -> [info.patternValues.first(), (m.getMethodAnnotation(PreAuthorize) ?: m.beanType.getAnnotation(PreAuthorize))?.value() ?: ''] }
    }
    // a route is safe when its own rule or the address rule in SecurityConfig stops this user; own password is everyone's
    static boolean openTo(DryRun app, List<String> roles, String url, String rule) {
        def who = new UsernamePasswordAuthenticationToken('someone', 'n/a', roles.collect { new SimpleGrantedAuthority(it) })
        (!rule || rule.contains('isAuthenticated') || roles.any { rule.contains(it - 'ROLE_') }) && app.urlRules.isAllowed('', url.replaceAll(/\{[^}]+}/, '1'), 'POST', who)
    }

    private static void rights(DryRun app, RequestMappingHandlerMapping routes) { app.with {
        def writes = writeRoutes(routes), openTo = { List<String> roles, String url, String rule -> openTo(app, roles, url, rule) }
        check('SC-01') {
            expect writes.size() > 50, "only ${writes.size()} write routes found"
            writes.findAll { url, rule -> !(url =~ /change-password/) && openTo(['ROLE_FIRM_VIEWER'], url, rule) }.each { url, rule -> fail("${url} has no rule that stops a viewer: '${rule}'") }
            def i = PathCases.busyFirm(app); signIn(ownerLogin, ['ROLE_FIRM_VIEWER'])
            no({ party('X', 'BUYER') }, 'party'); no({ product('X') }, 'product'); no({ sell(i.b, i.r, 1, 90) }, 'sale'); no({ edit(i.sale, rate: 1) }, 'bill edit'); no({ pay(i.sale, 1) }, 'payment')
            no({ receive(i.b, 1) }, 'cash payment'); no({ expense('RENT', 1) }, 'expense'); no({ income('MISC', 1) }, 'income'); no({ transfer(cash, bank, 1) }, 'transfer'); no({ account('X', 'BANK') }, 'account')
            no({ asset('X', 1) }, 'asset'); no({ takeLoan(1) }, 'loan'); no({ note('CREDIT', i.sale, 1) }, 'note'); no({ send('/settings', [firmName: 'X']) }, 'settings')
        }
        check('SC-02') {
            writes.findAll { url, rule -> url =~ /delete|deactivate|cancel/ && openTo(['ROLE_FIRM_VIEWER', 'ROLE_FIRM_EDITOR'], url, rule) }.each { url, rule -> fail("${url} is open to an editor: '${rule}'") }
            def i = PathCases.busyFirm(app); signIn(ownerLogin, ['ROLE_FIRM_VIEWER', 'ROLE_FIRM_EDITOR'])
            ["/expenses/${i.expense}/delete", "/income/${i.income}/delete", "/cash-payments/${i.cashPayment}/delete", "/transfers/${i.transfer}/delete", "/assets/${i.asset}/delete",
             "/products/${i.r}/delete", "/accounts/${bank}/deactivate", "/transactions/${i.sale}/cancel", "/loans/${loanEntries()[0].id}/delete"].each { url -> no({ send(url as String) }, url as String) }
            no({ deletePayment(i.sale) { true } }, 'payment delete')
        }
        check('SC-03') { PathCases.busyFirm(app); signIn(ownerLogin, ['ROLE_FIRM_VIEWER']); (PathCases.CSVS + ["/account-ledger/${bank}/export" as String]).each { expect page(it).status == 403, "${it} open without the export right" } }
    } }

    private static void firms(DryRun app) { app.with {
        check('SC-04') {
            def i = PathCases.busyFirm(app), a = [firm, ownerLogin, bank], theirLoan = loanEntries()[0].id; def before = picture(true), paymentId = tx(i.sale).paymentHistory.first().id
            newFirm(); def b = ok(party('Mine', 'BUYER')), r = ok(product('Mine', 0, 10, 5)), mine = ok(sell(b, r, 1, 9))
            no({ sell(i.b, r, 1, 9) }, 'their party'); no({ sell(b, i.r, 1, 9) }, 'their product'); no({ pay(i.sale, 1) }, 'their bill'); no({ pay(mine, 1, account: a[2]) }, 'their bank')
            no({ sell(b, r, 1, 9, paid: 1, from: a[2]) }, 'their bank while billing'); no({ receive(b, 1, account: a[2]) }, 'their bank for a receipt'); no({ receive(i.b, 1) }, 'their party for a receipt')
            no({ expense('RENT', 1, account: a[2]) }, 'their bank for an expense'); no({ transfer(cash, a[2], 1) }, 'transfer to their bank'); no({ note('CREDIT', i.sale, 1, party: b) }, 'note on their bill')
            no({ takeLoan(1, account: a[2]) }, 'loan into their bank'); no({ takeLoan(1, entry: theirLoan) }, 'their loan entry corrected')
            ["/expenses/${i.expense}/delete", "/income/${i.income}/delete", "/cash-payments/${i.cashPayment}/delete", "/transfers/${i.transfer}/delete", "/assets/${i.asset}/delete", "/products/${i.r}/delete",
             "/accounts/${a[2]}/deactivate", "/transactions/${i.sale}/delete-payment/${paymentId}", "/transactions/${mine}/delete-payment/${paymentId}", "/transactions/${i.sale}/cancel", "/loans/${theirLoan}/delete"].each { url -> no({ send(url as String) }, url as String) }
            ["/parties/${i.b}/summary", "/parties/${i.b}/history", "/transactions/${i.sale}/edit", "/transactions/${i.sale}/invoice", "/account-ledger/${a[2]}", "/expenses/${i.expense}/edit"]
                .each { def p = page(it as String); expect !p.text.contains('Ramesh Kirana') && !p.text.contains('Dry run entry'), "${it} shows the other firm's data" }
            useFirm(a[0] as Long, a[1] as String); expect picture(true) == before, "the other firm's books changed"
        }
    } }

    private static void staff(DryRun app) { app.with {
        check('SC-12') {
            def find = { String login -> users.findByUsername(login).orElse(null) }, me = find(ownerLogin).id, login = "${ownerLogin}v" as String, other = [firm, ownerLogin]
            def add = { Map m -> send('/firm/users', [username: login, password: 'dry-run-1', role: 'FIRM_VIEWER', capabilities: 'CAN_EXPORT'] + m) }
            no({ add(password: '123') }, 'short password'); no({ add(role: 'ADMIN') }, 'role above the firm'); no({ add(username: ownerLogin) }, 'login already used'); ok add([:])
            Long id = find(login).id; def given = { jdbc.queryForList('SELECT CAPABILITY FROM USER_CAPABILITY WHERE USER_ID = ?', String, id) }; expect given() == ['CAN_EXPORT'], "rights given: ${given()}"
            ok send("/firm/users/${id}/update", [role: 'FIRM_VIEWER']); expect given().empty, 'right not taken back'; ok send("/firm/users/${id}/role", [role: 'FIRM_EDITOR']); expect find(login).role == 'FIRM_EDITOR', 'role not changed'
            ok send("/firm/users/${id}/deactivate"); expect !find(login).active, 'still active'; ok send("/firm/users/${id}/activate"); ok send("/firm/users/${id}/reset-password", [newPassword: 'dry-run-2'])
            ['deactivate', 'delete'].each { how -> no({ send("/firm/users/${me}/${how}") }, "${how} myself") }; no({ send("/firm/users/${me}/role", [role: 'FIRM_VIEWER']) }, 'lower myself, the only admin')
            newFirm(); ['deactivate', 'delete'].each { how -> no({ send("/firm/users/${id}/${how}") }, "${how} another firm's user") }; no({ send("/firm/users/${id}/role", [role: 'FIRM_ADMIN']) }, "promote another firm's user")
            no({ send("/firm/users/${id}/reset-password", [newPassword: 'dry-run-3']) }, "reset another firm's password")
            useFirm(other[0] as Long, other[1] as String); ok send("/firm/users/${id}/delete"); expect find(login) == null, 'still there'
        }
        check('SC-13') {
            PathCases.busyFirm(app); def before = picture(true), signedIn = ownerLogin; Long id = firm; signIn('admin', ['ROLE_ADMIN'])
            ok send("/admin/firms/${id}/deactivate"); ok send("/admin/firms/${id}/activate"); useFirm(id, signedIn); expect picture(true) == before, 'books changed by switching the firm off and on'
        }
    } }

    /** Backup and firm delete: what a restored firm can still do, and that a deleted firm is really gone. */
    private static void wholeFirm(DryRun app) { app.with {
        def everything = {
            def i = PathCases.busyFirm(app); def p = ok(sell(i.b, i.r, 5, 90)); ok useAdvance(p, 100); ok editExpense(i.expense, amount: 450)
            ok note('DEBIT', i.purchase, 126, qty: 2); ok cancel(ok(sell(i.b, i.r, 2, 90.3))); ok sell(i.b, i.r, 3, 33.33); takeLoan(70); ok deleteLoanEntry(loanEntries()[0].id); ok expense('RENT', 30, date: lastYear); ok send('/settings/close-fy', [financialYear: FinancialYears.labelOf(lastYear)]); i
        }
        check('SC-08') {
            everything(); Long gone = firm; def kept = users.findByUsername('admin').get(); expect rows().values().any { it }, 'the firm must have data first'
            TenantContext.clear(); signIn('admin', ['ROLE_ADMIN']); ok send("/admin/firms/${gone}/delete"); firm = gone
            rows().findAll { table, left -> left && table != 'APP_USER' }.each { table, left -> fail("${left.size()} rows left in ${table}") }; expect !users.findByUsername(ownerLogin).present, 'owner can still log in'
            newFirm()
        }
        // the same backup with every file's text changed; null leaves the file out
        def rewrite = { byte[] zip, Closure change ->
            def out = new ByteArrayOutputStream(), from = new ZipInputStream(new ByteArrayInputStream(zip))
            new ZipOutputStream(out).withCloseable { to -> for (def e = from.nextEntry; e; e = from.nextEntry) {
                def raw = from.readAllBytes(); def file = e.name.contains('/') ? raw : change(e.name, new String(raw, 'UTF-8'))?.getBytes('UTF-8')
                if (file != null) { to.putNextEntry(new ZipEntry(e.name)); to << file; to.closeEntry() } } }
            out.toByteArray()
        }
        def restore = { byte[] zip, Long into, String login -> YearAccessCases.restore(app, zip, into, login) }
        check('SC-05') {
            def i = everything(); def before = picture(true); byte[] zip = backup.exportFirmCsvBundle(firm)
            ok send("/expenses/${i.expense}/delete"); ok sell(i.b, i.r, 7, 91); ok party('After the backup', 'BUYER', -50)
            ok restore(zip, firm, ownerLogin); def after = picture(true)
            (before.keySet() + after.keySet()).each { eq before[it], after[it], "restored ${it}" }
            no({ expense('RENT', 1, date: lastYear) }, 'the closed year stays closed after a restore')
        }
        check('SC-15') {
            ok expense('RENT', 30, date: lastYear); byte[] zip = backup.exportFirmCsvBundle(firm); def close = { ok send('/settings/close-fy', [financialYear: FinancialYears.labelOf(lastYear)]) }
            close(); no({ expense('RENT', 1, date: lastYear) }, 'closed'); ok restore(zip, firm, ownerLogin); ok expense('RENT', 1, date: lastYear); close(); no({ expense('RENT', 1, date: lastYear) }, 'closed again'); newFirm()
        }
        same('SC-09', { everything(); ok restore(backup.exportFirmCsvBundle(firm), firm, ownerLogin); expenses.findAll().findAll { it.expenseDate >= yearStart }*.id.each { ok send("/expenses/${it}/delete") } },
                      { def i = everything(); ok send("/expenses/${i.expense}/delete") })
        check('SC-14') {      // backups made before notes were part of them
            def i = PathCases.busyFirm(app); byte[] zip = rewrite(backup.exportFirmCsvBundle(firm)) { name, text -> name == 'CREDIT_DEBIT_NOTE.csv' ? null : text }
            ok note('CREDIT', i.sale, 5); ok restore(zip, firm, ownerLogin); expect rows()['CREDIT_DEBIT_NOTE'].empty, 'notes of the replaced bills are still there'; newFirm()
        }
        check('SC-19') {      // a backup of the version before the stock values were worked out again
            def s = ok(party('Supplier', 'SUPPLIER')), r = ok(product('Rice')); ok buy(s, r, 10, 10); ok sell(ok(party('Buyer', 'BUYER')), r, 5, 50); ok buy(s, r, 5, 20)
            jdbc.update('UPDATE INVENTORY SET STOCK_VALUE = 1, AVERAGE_PRICE = 1 WHERE FIRM_ID = ?', firm)
            ok restore(rewrite(backup.exportFirmCsvBundle(firm)) { name, text -> name == 'manifest.json' ? text.replaceFirst(/"schemaVersion": "\d+"/, '"schemaVersion": "11"') : text }, firm, ownerLogin)
            eq 150, inventory.getProductWiseSummary().totalValue, 'stock value right after the restore'; newFirm()
        }
        check('SC-20') {      // versions 9 and 7: rows belong to the owner's login, which is not in the backup; staff came with version 8, the walk-in party with 9
            ['9', '7'].each { String version ->
                def i = PathCases.busyFirm(app); ok sell(i.b, i.r, 3, 33.33); def before = picture(true), staff = "old${System.nanoTime()}" as String
                ok send('/firm/users', [username: staff, password: 'dry-run-1', role: 'FIRM_VIEWER', capabilities: 'CAN_EXPORT']); def logins = { jdbc.queryForList('SELECT U.USERNAME, U.ROLE, U.ACTIVE, C.CAPABILITY FROM APP_USER U LEFT JOIN USER_CAPABILITY C ON C.USER_ID = U.ID WHERE U.FIRM_ID = ? ORDER BY U.ID', firm) }, kept = logins()
                byte[] zip = rewrite(backup.exportFirmCsvBundle(firm)) { name, text ->
                    if (name == 'manifest.json') return text.replace('sourceFirmId', 'sourceOwnerUserId').replaceFirst(/"schemaVersion": "\d+"/, "\"schemaVersion\": \"${version}\"")
                    if (version == '7' && name in ['USER_CAPABILITY.csv', 'PERMISSION_AUDIT.csv', 'APP_USER.csv']) return null
                    if (version == '7' && name == 'PARTY.csv') text = text.readLines().findAll { !it.contains('Walk-in Customer') }.join('\n')
                    text.replaceFirst('"FIRM_ID"', name == 'APP_USER.csv' ? '"PARENT_FIRM_USER_ID"' : '"OWNER_USER_ID"')
                }
                ok party('After the backup', 'BUYER', -50); ok restore(zip, firm, ownerLogin); def after = picture(true)
                (before.keySet() + after.keySet()).each { eq before[it], after[it], "version ${version}, restored ${it}" }; expect logins() == kept, "logins ${logins()}"
                ok sell(null, products.findAll()[0].id, 1, 100, customer: 'Passer By', paid: 105); newFirm()
            }
        }
        check('SC-10') {
            everything(); byte[] zip = backup.exportFirmCsvBundle(firm); newFirm(); ok party('Mine', 'BUYER', -70)
            no({ restore(zip, firm, ownerLogin) }, "backup of a firm that is still here, into another firm")
        }
        check('SC-11') {
            everything(); def before = picture(true), old = ownerLogin; Long gone = firm; byte[] zip = backup.exportFirmCsvBundle(firm)
            TenantContext.clear(); signIn('admin', ['ROLE_ADMIN']); ok send("/admin/firms/${gone}/delete"); newFirm()
            ok restore(zip, firm, old); def after = picture(true); (before.keySet() + after.keySet()).each { eq before[it], after[it], "restored ${it}" }
        }
    } }

    private static void atOnce(DryRun app) { app.with {
        def together = { Closure<Map> action ->
            Long f = firm; def who = SecurityContextHolder.context.authentication, pool = Executors.newFixedThreadPool(2)
            try {
                return pool.invokeAll((1..2).collect { { -> TenantContext.setUserId(f); SecurityContextHolder.context.authentication = who
                    try { action.call() } finally { TenantContext.clear(); SecurityContextHolder.clearContext() } } as Callable<Map> })*.get()
            } finally { pool.shutdown() }
        }
        check('SC-06') {
            def b = ok(party('Buyer', 'BUYER')), c = ok(party('Buyer 2', 'BUYER')), r = ok(product('Rice', 0, 10, 50)), turn = [b, c] as java.util.concurrent.ConcurrentLinkedQueue
            def both = together { sell(turn.poll(), r, 10, 80) }; expect both.count { it.ok } == 1, "last stock sold ${both.count { it.ok }} times: ${both*.msg}"
        }
        check('SC-07') {
            def b = ok(party('Buyer', 'BUYER')), r = ok(product('Rice', 0, 100, 50)); ok receive(b, 500); def bills = (1..2).collect { ok(sell(b, r, 10, 80)) }
            def turn = bills as java.util.concurrent.ConcurrentLinkedQueue, both = together { useAdvance(turn.poll(), 500) }
            expect both.count { it.ok } == 1, "same advance used ${both.count { it.ok }} times: ${both*.msg}"
        }
        check('SC-18') {
            5.times {      // a firm without any bill yet, so both make the first number
                newFirm(); def turn = ['Rice', 'Sugar'].collect { [ok(party("Buyer of ${it}", 'BUYER')), ok(product(it, 0, 100, 50))] } as java.util.concurrent.ConcurrentLinkedQueue
                together { def t = turn.poll(); sell(t[0], t[1], 1, 80) }.each { ok it }; def n = transactions.findAll()*.fySequence.toSorted(); expect n == [1L, 2L], "numbers ${n}"
            }
        }
        check('LN-14') {
            def two = ok(account('Other Loan', 'LIABILITY'))
            6.times { int n ->
                ok takeLoan(1000 + n); def first = loanEntries()[0].id; ok takeLoan(2000 + n, loan: two); def second = loanEntries()[0].id
                def turn = [{ takeLoan(1000 + n, entry: first, loan: two) }, { takeLoan(2000 + n, entry: second, loan: loan) }] as java.util.concurrent.ConcurrentLinkedQueue
                together { turn.poll().call() }.each { ok it }
            }
        }
        check('SC-16') {
            def r = ok(product('Rice', 0, 100, 50)), s = ok(product('Sugar', 0, 100, 40)), bills = [ok(sell(ok(party('Buyer', 'BUYER')), r, 1, 80)), ok(sell(ok(party('Buyer 2', 'BUYER')), s, 1, 80))]
            10.times { int round ->
                def turn = [[bills[0], round % 2 ? r : s], [bills[1], round % 2 ? s : r]] as java.util.concurrent.ConcurrentLinkedQueue
                together { def t = turn.poll(); edit(t[0], productId: t[1]) }.each { ok it }
            }
        }
    } }

    /** Restore through the admin screen; the restored rows get new ids, so cash is looked up again. */
    static Map restore(DryRun app, byte[] zip, Long into, String login) { app.with {
        TenantContext.clear(); signIn('admin', ['ROLE_ADMIN']); def r = upload("/admin/firms/${into}/import", zip)
        useFirm(into, login); cash = accounts.findAll().find { it.type.name() == 'CASH' }?.id; r
    } }
}
