package com.trading.app.dryrun

import com.trading.app.entity.ledger.PaymentMode

/** Parts D, E and F of docs/end-to-end-test-cases.txt: changing bills, payments on bills, money from and to parties. */
class EditCases {

    static List<Closure> parts() { [{ changes(it) }, { payments(it) }, { partyMoney(it) }] }

    private static final Closure INITIAL = { it.remarks == 'Initial payment' }
    private static final Closure LATER   = { it.remarks != 'Initial payment' && it.paymentMode != PaymentMode.ADVANCE }
    private static final Closure ADVANCE = { it.paymentMode == PaymentMode.ADVANCE }

    private static void changes(DryRun app) { app.with {
        Long s = null, b = null, r = null, q = null
        def shop = { s = ok(party('Supplier', 'SUPPLIER')); b = ok(party('Buyer', 'BUYER')); r = ok(product('Rice', 5, 100, 50)); q = ok(product('Sugar', 12, 100, 30)) }
        // body: make the bill wrong, then correct it · right: type it correctly the first time
        def rightFirstTime = { String id, Closure wrong, Map change, Closure right ->
            same(id, { shop(); ok edit(change, wrong.call() as Long) }, { shop(); right.call() })
        }
        def untouched = { String id, Map change -> same(id,
            { shop(); def x = ok(sell(b, r, 40, 80, paid: 100)); ok buy(s, r, 100, 70); ok edit(change, x) },
            { shop(); ok sell(b, r, 40, 80, paid: 100); ok buy(s, r, 100, 70) }, true) }
        untouched('TE-01', [:])
        untouched('TE-02', [remarks: 'delivered by tempo'])
        rightFirstTime('TE-03', { ok(buy(s, r, 10, 60)) }, [quantity: 25], { ok buy(s, r, 25, 60) })
        rightFirstTime('TE-04', { ok(buy(s, r, 10, 60)) }, [rate: 75.5], { ok buy(s, r, 10, 75.5) })
        rightFirstTime('TE-05', { ok(buy(s, r, 10, 60)) }, [discountAmount: 90], { ok buy(s, r, 10, 60, discount: 90) })
        rightFirstTime('TE-06', { ok(sell(b, r, 10, 80)) }, [quantity: 3], { ok sell(b, r, 3, 80) })
        rightFirstTime('TE-07', { ok(sell(b, r, 10, 80)) }, [rate: 95], { ok sell(b, r, 10, 95) })
        rightFirstTime('TE-08', { ok(sell(b, r, 10, 80)) }, [productId: { q }], { ok sell(b, q, 10, 80) })
        rightFirstTime('TE-09', { ok(buy(s, r, 10, 60)) }, [productId: { q }], { ok buy(s, q, 10, 60) })
        check('TE-10') {
            shop(); def x = ok(sell(b, r, 10, 80, paid: 100)), d = [today.minusDays(5), yearStart].max()
            ok edit(x, transactionDate: d)
            expect tx(x).paymentHistory.every { it.paymentDate == d }, 'payment date must move with the bill'
            expect journal.findAll().findAll { it.sourceRef in ["transaction:${x}".toString(), "cogs:${x}".toString()] }.every { it.entryDate == d }, 'voucher dates must move'
        }
        check('TE-11') { shop(); def x = ok(sell(b, r, 10, 80)); no({ edit(x, transactionDate: lastYear) }, 'moved to last year') }
        check('TE-12') { shop(); def x = ok(sell(b, r, 10, 80)); no({ edit(x, type: 'PURCHASE') }, 'sale turned into purchase') }
        check('TE-13') {
            shop(); def x = ok(sell(b, r, 10, 80, paid: 500)); no({ edit(x, quantity: 1) }, 'bill below payment at billing')
            def y = ok(sell(b, r, 10, 80)); ok pay(y, 500); no({ edit(y, quantity: 1) }, 'bill below later payment')
        }
        rightFirstTime('TE-14', { ok(sell(b, r, 10, 80, paid: 100)) }, [initialAmount: 250], { ok sell(b, r, 10, 80, paid: 250) })
        rightFirstTime('TE-15', { ok(sell(b, r, 10, 80, paid: 100)) }, [initialAccountId: { bank }], { ok sell(b, r, 10, 80, paid: 100, from: bank) })
        rightFirstTime('TE-16', { ok(sell(b, r, 10, 80, paid: 100)) }, [initialAmount: 0], { ok sell(b, r, 10, 80) })
        rightFirstTime('TE-17', { ok(buy(s, r, 10, 60)) }, [initialAmount: 300, initialAccountId: { bank }], { ok buy(s, r, 10, 60, paid: 300, from: bank) })
        def paidThreeWays = { def qty -> shop(); ok receive(b, 200); def x = ok(sell(b, r, qty, 80, paid: 100)); ok pay(x, 50, account: bank); ok useAdvance(x, 150); x }
        same('TE-18', { ok edit(paidThreeWays(10) as Long, quantity: 12) }, { paidThreeWays(12) })
        check('TE-19') { shop(); def p = ok(product('Dal')), x = ok(buy(s, p, 10, 60)); ok sell(b, p, 8, 80); no({ edit(x, quantity: 7) }, 'purchase below sold'); ok edit(x, quantity: 8) }
        check('TE-20') { shop(); def p = ok(product('Dal')), x = ok(buy(s, p, 10, 60)); ok sell(b, p, 8, 80); no({ edit(x, productId: q) }, 'product swapped on a sold purchase') }
        same('TE-21', { shop(); ok edit(ok(sell(b, r, 10, 80, paid: 100)), remarks: 'x', initialAmount: null, initialAccountId: null) },
                      { shop(); ok sell(b, r, 10, 80, paid: 100) })
        check('TE-22') { shop(); def x = ok(sell(b, r, 60, 80)); no({ edit(x, quantity: 101) }, 'more than in stock'); ok edit(x, quantity: 100) }
        same('TE-23', { shop(); def p = ok(product('Dal')), x = ok(buy(s, p, 10, 60)); ok sell(b, p, 8, 100); ok edit(x, rate: 70) },
                      { shop(); def p = ok(product('Dal')); ok buy(s, p, 10, 70); ok sell(b, p, 8, 100) })
        def typedLikeInitial = { def qty -> shop(); def x = ok(sell(b, r, qty, 80)); ok pay(x, 50, account: bank, remarks: 'Initial payment'); x }
        check('TE-25') {
            shop(); def p = ok(product('Ghee', 12, 50, 400)), x = ok(sell(b, p, 2, 500)), notice = { page("/transactions/${x}/edit").text =~ /id="gstDiffers"/ }
            expect !notice(), 'told though bill and product agree'; ok editProduct(p, [gstRate: 5]); def html = page("/transactions/${x}/edit").text
            expect((html =~ /(?s)id="gstDiffers".*12%.*120\.00.*Ghee.*5%/).find(), 'no word that the bill has 12% and the product 5%')
            ok edit(x, remarks: 'seen'); eq 120, tx(x).gstAmount, 'GST after a save that changes no figure'; ok edit(x, quantity: 3); eq 75, tx(x).gstAmount, 'GST of 3 x 500 at the rate of today'; expect !notice(), 'still told after the change'
        }
        same('TE-24', { ok edit(typedLikeInitial(10) as Long, quantity: 12) }, { typedLikeInitial(12) })
    } }

    private static void payments(DryRun app) { app.with {
        Long s = null, b = null, r = null
        def sale = { Map opt = [:] -> s = ok(party('Supplier', 'SUPPLIER')); b = ok(party('Buyer', 'BUYER')); r = ok(product('Rice', 0, 100, 50)); ok(sell(opt, b, r, 10, 80)) }
        check('PM-01') { def x = sale(); ok pay(x, 300); eq 500, due(x), 'due'; eq 300, book(cash), 'cash' }
        check('PM-02') { def x = sale(); ok pay(x, 300, account: bank); eq 500, due(x), 'due'; eq 300, book(bank), 'bank' }
        check('PM-03') {
            def d = [today.minusDays(3), yearStart].max(); def x = sale(date: [today.minusDays(6), yearStart].max()); ok pay(x, 300, account: bank, date: d)
            expect journal.findAll().any { it.sourceRef?.startsWith('payment:') && it.entryDate == d }, 'voucher must carry the cheque date'
        }
        check('PM-04') { def x = sale(); no({ pay(x, 10, date: today.plusDays(1)) }, 'paid tomorrow'); no({ pay(x, 10, date: today.minusDays(1)) }, 'paid before the bill') }
        check('PM-05') { def x = sale(); no({ pay(x, 800.01) }, 'more than due'); ok pay(x, 800); no({ pay(x, 1) }, 'bill already settled'); no({ pay(x, 0) }, 'zero'); no({ pay(x, -5) }, 'negative') }
        check('PM-06') { def x = sale(); ok receive(b, 500); ok useAdvance(x, 300); eq 500, due(x), 'due'; eq 200, partyOf(b).advanceReceived, 'advance left'; def y = ok(sell(b, r, 5, 80)); no({ useAdvance(y, 201) }, 'more than the advance left') }
        check('PM-07') { def x = sale(); ok receive(b, 500); ok useAdvance(x, 100); no({ useAdvance(x, 100) }, 'second advance on one bill') }
        same('PM-08', { def x = sale(); ok pay(x, 300, account: bank); ok deletePayment(x, LATER) }, { sale() })
        same('PM-09', { def x = sale(paid: 300); ok deletePayment(x, INITIAL) }, { sale() })
        same('PM-10', { def x = sale(); ok receive(b, 500); ok useAdvance(x, 300); ok deletePayment(x, ADVANCE) }, { sale(); ok receive(b, 500) })
        check('PM-11') {
            def x = sale(); no({ pay(x, 10, mode: 'CHEQUE') }, 'cheque without a bank'); no({ pay(x, 10, mode: 'CHEQUE', account: loan) }, 'cheque into a loan')
            no({ pay(x, 10, mode: 'CHEQUE', account: cash) }, 'cheque into cash'); no({ pay(x, 10, mode: 'GIFT') }, 'unknown mode')
        }
        check('PM-12') {
            def x = sale(paid: 300), other = ok(sell(b, r, 1, 80)), paymentId = tx(x).paymentHistory.first().id
            no({ send("/transactions/${other}/delete-payment/${paymentId}") }, "payment of another bill")
        }
    } }

    private static void partyMoney(DryRun app) { app.with {
        check('CP-01') { def b = ok(party('Buyer', 'BUYER')); ok receive(b, 500); eq 500, partyOf(b).advanceReceived, 'advance'; eq 500, book(cash), 'cash'; eq 0, profit(), 'profit' }
        check('CP-02') { def b = ok(party('Buyer', 'BUYER', -300)); ok receive(b, 500); eq 200, partyOf(b).advanceReceived, 'advance'; eq 0, partyOf(b).advanceGiven, 'old due' }
        check('CP-03') { def s = ok(party('Supplier', 'SUPPLIER', 300)); ok give(s, 500, account: bank); eq 200, partyOf(s).advanceGiven, 'advance given'; eq 0, partyOf(s).advanceReceived, 'old payable' }
        check('CP-04') { def b = ok(party('Buyer', 'BUYER')); ok receive(b, 500); ok give(b, 200); eq 300, partyOf(b).advanceReceived, 'advance'; eq 300, book(cash), 'cash' }
        check('CP-05') {
            def s = ok(party('Supplier', 'SUPPLIER')); ok give(s, 500); def x = ok(buy(s, ok(product('Rice')), 10, 80)); ok useAdvance(x, 400)
            eq 400, due(x), 'due'; eq 100, partyOf(s).advanceGiven, 'advance left'; eq(-300, net(s), 'net')
        }
        def remove = { Long id -> ok send("/cash-payments/${id}/delete") }
        same('CP-06', { def b = ok(party('Buyer', 'BUYER', -300)), s = ok(party('Supplier', 'SUPPLIER')); remove ok(receive(b, 500)); remove ok(give(s, 70)) },
                      { ok party('Buyer', 'BUYER', -300); ok party('Supplier', 'SUPPLIER') })
        check('CP-07') {
            def b = ok(party('Buyer', 'BUYER')), p = ok(receive(b, 500)), x = ok(sell(b, ok(product('Rice', 0, 100, 50)), 10, 80)); ok useAdvance(x, 400)
            no({ send("/cash-payments/${p}/delete") }, 'receipt whose advance is used on a bill')
        }
        same('CP-08', { def b = ok(party('Buyer', 'BUYER')), p = ok(give(b, 300)); ok receive(b, 500); remove p },
                      { def b = ok(party('Buyer', 'BUYER')); ok receive(b, 500) })
        check('CP-09') { def b = ok(party('Buyer', 'BUYER')); no({ receive(b, 10, mode: 'OPENING') }, 'mode OPENING'); no({ receive(b, 10, mode: 'ADVANCE') }, 'mode ADVANCE') }
        check('CP-10') {
            def b = ok(party('Buyer', 'BUYER')); no({ receive(b, 10, account: loan) }, 'into a loan')
            no({ receive(b, 10, account: accounts.findAll().find { it.accountHolderName == 'Sales' }.id) }, 'into the Sales ledger')
        }
        check('CP-15') {
            def b = ok(party('Buyer', 'BUYER')), s = ok(party('Supplier', 'SUPPLIER')); ['ONLINE', 'BANK_TRANSFER', 'CHEQUE'].each { how -> no({ receive(b, 10, mode: how, account: cash) }, "${how} into cash"); ok receive(b, 10, mode: how, account: bank) }
            no({ give(s, 10, mode: 'CASH', account: bank) }, 'cash out of the bank'); eq 30, book(bank), 'bank'; eq 0, book(cash), 'cash'
            def text = page("/cash-payments/new?partyId=${s}").text; expect text.contains('function guessType') && text.contains('data-type="BANK"') && text.contains('data-type="SUPPLIER"'), 'the page cannot pick the type and the account by itself'
            expect page("/cash-payments/new").model.defaultAccountId == cash, 'usual cash account'; ok give(b, 5), 'money paid back to a buyer'
        }
        check('CP-11') {
            def b = ok(party('Buyer', 'BUYER')); no({ receive(b, 10, date: today.plusDays(1)) }, 'future date')
            no({ receive(b, 0) }, 'zero'); no({ receive(b, -5) }, 'negative'); no({ receive(b, 10000001) }, 'above 1 crore')
        }
        check('CP-13') {      // the year before is still open, so its balance sheet must not show money that came later
            def b = ok(party('Buyer', 'BUYER')), s = ok(party('Supplier', 'SUPPLIER')), r = ok(product('Rice', 0, 100, 50)), came = yearStart.plusDays(4), before = yearStart.minusDays(3)
            ok receive(b, 1000, date: came); ok give(s, 1000, date: came)
            no({ sell(b, r, 10, 100, date: before, from: 'ADVANCE', paid: 1000) }, 'sale dated before its advance came'); no({ buy(s, r, 10, 100, date: before, from: 'ADVANCE', paid: 1000) }, 'purchase dated before its advance was given')
            def x = ok(sell(b, r, 10, 100, date: before)); no({ useAdvance(x, 1000, date: came.minusDays(1)) }, 'used the day before it came'); ok useAdvance(x, 1000, date: came)
            def y = ok(buy(s, r, 10, 100, date: came.plusDays(2), from: 'ADVANCE', paid: 400)); no({ edit(y, transactionDate: came.minusDays(1)) }, 'bill moved to before its advance'); ok edit(y, transactionDate: came)
            eq 0, partyOf(b).advanceReceived, 'advance left'; eq 600, partyOf(s).advanceGiven, 'advance given left'
        }
        check('CP-14') {
            def b = ok(party('Buyer', 'BUYER')), r = ok(product('Rice', 0, 100, 50)), day = yearStart.plusDays(4)
            ok receive(b, 300, date: day); ok give(b, 300, date: day.plusDays(5)); ok receive(b, 300, date: day.plusDays(9)); no({ sell(b, r, 1, 300, date: day.plusDays(1), from: 'ADVANCE', paid: 300) }, 'an advance that was paid back since')
            def c = ok(party('Second Buyer', 'BUYER')), first = ok(receive(c, 500, date: day)); ok sell(c, r, 5, 100, date: day.plusDays(1), from: 'ADVANCE', paid: 500); def later = ok(receive(c, 500, date: day.plusDays(9)))
            no({ send("/cash-payments/${first}/delete") }, 'the receipt the bill was paid from, though as much came later'); remove later
            def d = ok(party('Third Buyer', 'BUYER')); ok receive(d, 300, date: day); ok give(d, 300, date: day.plusDays(4)); def second = ok(receive(d, 300, date: day.plusDays(8))); ok sell(d, r, 1, 300, date: day.plusDays(9), from: 'ADVANCE', paid: 300)
            no({ send("/cash-payments/${second}/delete") }, 'the receipt the bill was paid from: the earlier one was paid back')
            def e = ok(party('Fourth Buyer', 'BUYER')); ok receive(e, 300, date: day); ok sell(e, r, 1, 300, date: day.plusDays(1), from: 'ADVANCE', paid: 300); ok give(e, 200, date: day.plusDays(2)); remove ok(receive(e, 200, date: day.plusDays(3)))
            def f = ok(party('Fifth Buyer', 'BUYER')); ok receive(f, 300, date: day); ok sell(f, r, 1, 300, date: day, from: 'ADVANCE', paid: 300); ok give(f, 200, date: day); remove ok(receive(f, 50, date: day))      // all on one day
        }
        check('CP-12') {
            def o = ok(party('Both', 'BOTH')); ok receive(o, 1000); def x = ok(sell(o, ok(product('Rice', 0, 100, 50)), 20, 80)); ok useAdvance(x, 1000)
            ok give(o, 400); ok deletePayment(x, ADVANCE); eq 1000, net(o), 'net: 1,600 sold + 400 given - 1,000 received'
        }
    } }
}
