package com.trading.app.dryrun

/** Parts A, B and C of docs/end-to-end-test-cases.txt: parties, products and stock, new bills. */
class TradeCases {

    static List<Closure> parts() { [{ parties(it) }, { products(it) }, { bills(it) }] }

    private static void parties(DryRun app) { app.with {
        check('PA-01') {
            [Buyer: 'BUYER', Supplier: 'SUPPLIER', Both: 'BOTH'].each { n, t -> eq 0, net(ok(party(n, t))), n }
            expect journal.findAll().empty, 'no voucher expected'
        }
        def sides = { Long id, def receive, def pay, def taken, def given ->
            def d = statements.getDues(statements.getBalanceSheet(today).bs)
            eq receive, d.toReceiveTotal, 'to receive'; eq pay, d.toPayTotal, 'to pay'
            eq taken, d.advanceTaken, 'advance taken'; eq given, d.advanceGiven, 'advance given'
            eq receive + given - pay - taken, net(id), 'Parties page'
        }
        check('PA-15') {
            def b = ok(party('Buyer', 'BUYER', -7000)), r = ok(product('Rice', 0, 100, 50)); ok sell(b, r, 1, 10107); def stored = { jdbc.queryForList('SELECT ID, VERSION, CURRENT_BALANCE FROM PARTY WHERE FIRM_ID = ? ORDER BY ID', firm).toString() }
            jdbc.update('UPDATE PARTY SET CURRENT_BALANCE = 1 WHERE ID = ?', b); def before = stored()
            expect page('/search?q=Buyer').model.values().find { it instanceof List }.find { it.type == 'Party' }.description.contains('You will receive ₹17,107'), 'search'; eq 17107, page('/parties').model.parties.find { it.id == b }.netBalance, 'Parties page'
            expect page('/').text.contains('You will receive ₹<span>17,107'), 'Home'; expect stored() == before, 'opening a page changed the party'; jdbc.update('UPDATE PARTY SET CURRENT_BALANCE = 10107 WHERE ID = ?', b)
        }
        check('PA-02') { sides ok(party('Buyer', 'BUYER', -1000)), 1000, 0, 0, 0 }
        check('PA-03') { sides ok(party('Supplier', 'SUPPLIER', 1000)), 0, 1000, 0, 0 }
        check('PA-04') {
            def b = ok(party('Buyer', 'BUYER', 1000)); sides b, 0, 0, 1000, 0
            def s = ok(sell(b, ok(product('Rice', 0, 10, 50)), 2, 100, from: 'ADVANCE', paid: 200))
            eq 0, due(s), 'due after using the advance'; eq(-800, net(b), 'advance left')
        }
        check('PA-05') {
            def s = ok(party('Supplier', 'SUPPLIER', -1000)); sides s, 0, 0, 0, 1000
            def b = ok(buy(s, ok(product('Rice')), 2, 100)); ok useAdvance(b, 200)
            eq 0, due(b), 'due'; eq 800, net(s), 'advance left'
        }
        check('PA-06') {
            def a = ok(party('Both owes', 'BOTH', -700)), b = ok(party('Both owed', 'BOTH', 300))
            eq 700, net(a), 'owes us'; eq(-300, net(b), 'we owe')
        }
        check('PA-07') { no({ party('Buyer', 'BUYER', 100, [openingBalanceDate: today.plusDays(1)]) }, 'future opening date') }
        check('PA-08') { def b = ok(party('Buyer', 'BUYER', -100)); no({ editParty(b, [openingBalance: 500]) }, 'changed opening balance') }
        check('PA-09') {
            def b = ok(party('Old Name', 'BUYER')); def s = ok(sell(b, ok(product('Rice', 0, 10, 50)), 1, 100))
            def before = net(b); ok editParty(b, [name: 'New Name'])
            eq before, net(b), 'balance'; expect tx(s).customerName == 'Old Name', 'bill must keep the old name'
        }
        check('PA-10') {
            def b = ok(party('Buyer', 'BUYER')); ok editParty(b, [type: 'BOTH'])
            ok sell(b, ok(product('Rice', 0, 10, 50)), 1, 100); no({ editParty(b, [type: 'SUPPLIER']) }, 'type change with history')
        }
        check('PA-11') {
            no({ party('', 'BUYER') }, 'blank name'); no({ party('A1', 'BUYER', 0, [phone: '123']) }, 'bad phone')
            no({ party('A2', 'BUYER', 0, [gstNumber: 'ABC']) }, 'bad GSTIN')
            no({ party('A3', 'BUYER', 0, [category: 'BUSINESS']) }, 'business without GSTIN')
        }
        check('PA-12') {
            def b = ok(party('Buyer', 'BUYER', 0, [maxTransactionAmount: 1000])), r = ok(product('Rice', 0, 100, 50))
            no({ sell(b, r, 11, 100) }, 'bill above limit'); def s = ok(sell(b, r, 10, 100))
            no({ edit(s, quantity: 11) }, 'edit above limit'); no({ receive(b, 1001) }, 'cash payment above limit'); ok receive(b, 1000)
        }
        check('PA-13') { no({ party('Me', 'PROPRIETOR') }, 'proprietor by hand') }
        check('PA-14') {
            def b = ok(party('Buyer', 'BUYER')), s = ok(party('Supplier', 'SUPPLIER')), r = ok(product('Rice', 0, 10, 50))
            no({ sell(s, r, 1, 100) }, 'sale to a supplier'); no({ buy(b, r, 1, 100) }, 'purchase from a buyer')
        }
    } }

    private static void products(DryRun app) { app.with {
        check('PR-01') { def p = ok(product('Rice')); eq 0, stock(p), 'stock'; expect journal.findAll().empty, 'no voucher expected' }
        check('PR-02') {
            ok product('Rice', 5, 50, 60); eq 3000, book('Inventory'), 'Inventory ledger'
            eq 3000, inventory.getProductWiseSummary().totalValue, 'Stock page'; eq 0, profit(), 'profit'
        }
        same('PR-03', { ok editProduct(ok(product('Rice', 5, 50, 60)), [openingStock: 40, openingStockRate: 55]) },
                      { ok product('Rice', 5, 40, 55) })
        check('PR-04') {
            def r = ok(product('Rice', 0, 50, 60)); ok sell(ok(party('Buyer', 'BUYER')), r, 30, 100)
            no({ editProduct(r, [openingStock: 20]) }, 'opening stock below sold'); ok editProduct(r, [openingStock: 30])
        }
        check('PR-05') {
            def r = ok(product('Rice', 0, 50, 60)); def before = ledger.getTrialBalance(today).drTotal
            ok editProduct(r, [name: 'Basmati', hsnCode: '1007', minStockLevel: 5]); eq before, ledger.getTrialBalance(today).drTotal, 'books'
        }
        check('PR-06') {
            def r = ok(product('Rice', 5, 50, 60)), b = ok(party('Buyer', 'BUYER')); def old = ok(sell(b, r, 1, 100))
            ok editProduct(r, [gstRate: 18]); ok edit(old, remarks: 'checked')
            eq 5, tx(old).gstAmount, 'GST of the old bill'; eq 18, tx(ok(sell(b, r, 1, 100))).gstAmount, 'GST of a new bill'
        }
        same('PR-07', { ok send("/products/${ok(product('Rice', 5, 50, 60))}/delete") }, {})
        check('PR-08') {
            def r = ok(product('Rice', 0, 50, 60)); ok sell(ok(party('Buyer', 'BUYER')), r, 1, 100)
            no({ send("/products/${r}/delete") }, 'product with bills')
        }
        check('PR-09') {
            no({ product('') }, 'blank name'); no({ product('A', 0, -1, 5) }, 'negative stock')
            no({ product('B', 0, 1, -5) }, 'negative rate'); no({ product('C', 150) }, 'GST 150%')
        }
        check('PR-11') {
            def found = page('/products/hsn?q=soya+oil'); expect found.status == 200 && found.text.startsWith('[{"code":"1507",'), "answer: ${found.text.take(80)}"
            expect page('/products/new').text.contains('data-search-url="/products/hsn"'), 'the field searches'
            def r = ok(product('Soya Oil', 5, 0, 0, [hsnCode: ' 15079010 '])); eq 15079010, products.findById(r).get().hsnCode as BigDecimal, 'code'
            ['150', '15079', '1507901', 'soya oil', '150790101'].each { code -> no({ product("With ${code}", 5, 0, 0, [hsnCode: code]) }, "code ${code}"); no({ editProduct(r, [hsnCode: code]) }, "changed to ${code}"); no({ sendJson('/products/api', [name: "Quick ${code}", unit: 'kg', hsnCode: code]) }, "quick-add with ${code}") }
            ok editProduct(r, [hsnCode: '1234']); ok editProduct(r, [hsnCode: '']); eq 1, products.count(), 'products'
        }
    } }

    private static void bills(DryRun app) { app.with {
        Long s = null, b = null, r = null
        def shop = { def gst = 5 -> s = ok(party('Supplier', 'SUPPLIER')); b = ok(party('Buyer', 'BUYER')); r = ok(product('Rice', gst, 100, 50)) }
        check('TX-01') { shop(); ok buy(s, r, 10, 60); eq(-630, net(s), 'owed'); eq 110, stock(r), 'stock'; eq 5600, book('Inventory'), 'stock value' }
        check('TX-02') { shop(); ok buy(s, r, 10, 60, paid: 630, from: bank); eq 0, net(s), 'owed'; eq(-630, book(bank), 'bank') }
        check('TX-03') { shop(); ok buy(s, r, 10, 60, paid: 200); eq(-430, net(s), 'owed'); eq(-200, book(cash), 'cash') }
        check('TX-04') { shop(); ok sell(b, r, 10, 80); eq 840, net(b), 'due'; eq 90, stock(r), 'stock'; eq 300, profit(), 'profit' }
        check('TX-05') { shop(); ok sell(b, r, 10, 80, paid: 840, from: bank); eq 0, net(b), 'due'; eq 840, book(bank), 'bank' }
        check('TX-06') { shop(); ok sell(b, r, 10, 80, paid: 340); eq 500, net(b), 'due'; eq 340, book(cash), 'cash' }
        check('TX-07') {
            shop(); def p = ok(product('Sugar', 10)); ok buy(s, p, 10, 100, discount: 200); eq 880, tx(ok(buy(s, p, 10, 100, discount: 200))).amount, 'bill'
            eq 1600, book('Inventory') - 5000, 'stock cost net of discount'
            def sale = tx(ok(sell(b, p, 10, 120, discount: 100))); eq 110, sale.gstAmount, 'GST'; eq 300, profit(), 'profit'
        }
        check('TX-08') { shop(18); def sale = tx(ok(sell(b, r, 3, 33.33))); eq 18.00, sale.gstAmount, 'GST'; eq 118, sale.amount, 'bill, rounded to the rupee as printed'; eq 0.01, sale.roundOff, 'round-off' }
        check('TX-09') { shop(0); eq 800, tx(ok(sell(b, r, 10, 80))).amount, 'bill'; eq 0, book('GST Output'), 'GST' }
        check('TX-10') {
            shop(); def w = ok(sell(null, r, 1, 100, customer: 'Passer By', paid: 105)); expect tx(w).customerName == 'Passer By', 'typed name'
            eq 105, book(cash), 'cash'; eq 0, due(w), 'due'
        }
        check('TX-11') { shop(); no({ sell(null, r, 1, 100, paid: 105) }, 'walk-in without a name') }
        check('TX-12') { shop(); no({ sell(b, r, 100.01, 80) }, 'more than in stock') }
        check('TX-13') { shop(); ok sell(b, r, 40, 80); ok sell(b, r, 60, 80); eq 0, stock(r), 'stock'; eq 0, book('Inventory'), 'stock value' }
        check('TX-14') { shop(); no({ sell(b, r, 1, 100, paid: 105.01) }, 'paid more than the bill') }
        check('TX-15') {
            shop(); no({ sell(b, r, 0, 80) }, 'zero quantity'); no({ sell(b, r, -1, 80) }, 'negative quantity'); no({ sell(b, r, 1, 0) }, 'zero rate')
            no({ sell(b, r, 1, -5) }, 'negative rate'); no({ sell(b, r, 1, 80, discount: 81) }, 'discount above value'); no({ sell(b, r, 1, 80, discount: -1) }, 'negative discount')
        }
        check('TX-16') { shop(); no({ sell(b, r, 1, 80, date: today.plusDays(1)) }, 'dated tomorrow') }
        check('TX-17') {
            shop(0); ok receive(b, 500); def x = ok(sell(b, r, 10, 80, from: 'ADVANCE', paid: 300))
            eq 500, due(x), 'due'; eq 200, partyOf(b).advanceReceived, 'advance left'; eq 300, net(b), 'net'
        }
        check('TX-18') { shop(0); ok receive(b, 500); no({ sell(b, r, 10, 80, from: 'ADVANCE', paid: 501) }, 'more advance than available') }
        check('TX-19') {
            shop(); no({ sell(b, r, 1, 100, paid: 50, from: loan) }, 'paid into a loan'); def sales = accounts.findAll().find { it.accountHolderName == 'Sales' }.id
            no({ sell(b, r, 1, 100, paid: 50, from: sales) }, 'paid into the Sales ledger'); no({ buy(s, r, 1, 100, paid: 50, from: loan) }, 'paid from a loan')
        }
        check('TX-25') {
            shop(); def own = ok(sell(b, r, 1, 80)), typed = ok(sell(b, r, 1, 80, invoice: ' DT-7 ')), bought = ok(buy(s, r, 1, 60)), year = com.trading.app.util.FinancialYears.labelOf(today)
            def everywhere = { Long id, String number ->
                expect page("/transactions/${id}/invoice").model.invoice.invoiceNumber == number, "printed: ${page("/transactions/${id}/invoice").model.invoice.invoiceNumber}"
                expect page('/transactions').model.transactions.find { it.id == id }.billNumber == number && page("/transactions/${id}/edit").text.contains(number), "${number} on the list and the bill"
                expect page('/transactions/export?format=csv').text.contains(number), "${number} in the CSV" }
            everywhere own, "${year}/${tx(own).fySequence}".toString(); everywhere typed, 'DT-7'; expect page('/transactions').model.transactions.find { it.id == bought }.billNumber == null, 'a purchase without a number'
            no({ sell(b, r, 1, 80, invoice: 'dt-7') }, 'the same number on another sale'); no({ sell(b, r, 1, 80, invoice: "${year}/99") }, "a number of the app's own kind"); no({ edit(own, invoiceNumber: 'DT-7') }, 'the same number by an edit')
            ok edit(typed, remarks: 'seen'); ok buy(s, r, 1, 60, invoice: 'DT-7'), 'a supplier may use the same number'; ok cancel(typed); ok sell(b, r, 1, 80, invoice: 'DT-7'), 'after the first was cancelled'
        }
        check('TX-20') { shop(); def n = (1..3).collect { tx(ok(sell(b, r, 1, 80))).fySequence as Long }; expect n == [n[0], n[0] + 1, n[0] + 2], "numbers ${n}" }
        check('TX-21') {
            shop(0); def p = ok(product('Sugar')); ok buy(s, p, 10, 10); ok sell(b, p, 5, 30); eq 50, book('Cost of Goods Sold'), 'cost of first sale'
            ok buy(s, p, 5, 20); ok sell(b, p, 5, 30); eq 125, book('Cost of Goods Sold'), 'cost of both (second: 5 at 10 and 5 at 20 = 15 average)'
        }
    } }
}
