package com.trading.app.dryrun

import static com.trading.app.dryrun.ImportCases.*

/** Part P of docs/end-to-end-test-cases.txt, continued: what is read from the PDF of a bill, and its payment. */
class ImportReading {

    private static final List<String> HEAD = ['TAX INVOICE', 'Krishna Mills', 'GSTIN: 27AAPFU0939F1ZV', 'Invoice No: KM77', 'Bill To', 'Dry Run Traders', 'GSTIN: 09AAAAA0000A1Z0', '']

    /** A row with its columns under each other: serial, name, HSN, GST, quantity, unit, rate, discount, amount. */
    private static String row(Object... cells) {
        [5, 22, 9, 6, -9, 6, -11, -9, -12].withIndex().collect { int width, int i -> def text = (cells.size() > i ? cells[i] : '').toString(); width > 0 ? text.padRight(width) : text.padLeft(-width) + '  ' }.join('').stripTrailing()
    }
    private static final String COLUMNS = row('S.No', 'Description', 'HSN', 'GST%', 'Qty', 'Unit', 'Rate', 'Discount', 'Amount')

    static void cases(DryRun app) { app.with {
        Long s = null, r = null, g = null
        def shop = { s = ok(party('Krishna Mills', 'SUPPLIER', 0, [gstNumber: '27AAPFU0939F1ZV'])); r = ok(product('Rice', 5, 100, 50, [hsnCode: '1006'])); g = ok(product('Sugar', 5, 100, 40, [hsnCode: '1701'])) }
        def ours = { ok send('/settings', [firmName: 'Dry Run Traders', ownerName: 'Ramesh', overdueThresholdDays: 30, gstNumber: '09AAAAA0000A1Z0']) }
        def paidOn = { Long product -> def t = transactions.findAll().collect { tx(it.id) }.find { it.product.id == product }; amount(t.paymentHistory.sum { it.amount } ?: 0.0G) }
        def paper = { bill(app, 'PURCHASE', s, [RICE, SUGAR], [r, g]) }      // 630 + 2,100 with GST

        same('BI-13', { shop(); ok save(app, paper(), [:], [paidAmount: 1000, initialAccountId: bank]) },
                      { shop(); ok buy(s, r, 10, 60, paid: 630, from: bank); ok buy(s, g, 40, 50, paid: 370, from: bank) })
        check('BI-14') {
            shop(); def told = null, page = paper()
            no({ told = save(app, page, [:], [paidAmount: 2730.01]) }, 'more than the bill'); expect told.msg?.contains('2730.01') && told.msg.contains('2730.00'), "message: ${told.msg}"
            no({ save(app, page, ['1.take': null], [paidAmount: 631]) }, 'more than the one line that is ticked'); no({ save(app, page, [:], [paidAmount: 0.005]) }, 'half a paisa')
            eq 0, transactions.count(), 'bills after the refusals'; eq 0, book(cash), 'cash after the refusals'
            def saved = save(app, page, [:], [paidAmount: 2730]); ok saved; eq 630, paidOn(r), 'rice'; eq 2100, paidOn(g), 'sugar'; eq(-2730, book(cash), 'cash, paid once'); eq 0, net(s), 'nothing owed'
            expect saved.msg.contains('2 lines'), "message: ${saved.msg}"
            ok save(app, paper(), [:], [invoiceNumber: 'A-5']); no({ told = save(app, paper(), [:], [invoiceNumber: ' a-5 ']) }, 'the same bill again, in small letters'); expect told.msg?.toUpperCase()?.contains('A-5'), "message: ${told.msg}"
            page = paper(); page.getAttribute('billDraft_dry').duplicateOfTransactionId = 1L; expect review(app, page).contains('name="invoiceNumber"'), 'a number that was read wrongly cannot be corrected'; ok save(app, page, [:], [invoiceNumber: 'A-6']), 'with the number corrected'
            ok save(app, paper(), [:], [invoiceNumber: 'A-5', invoiceDate: com.trading.app.util.FinancialYears.startOf(today).minusDays(1)]), 'the number of this year on a bill of last year'
        }
        check('BI-15') {
            shop(); ours(); def page = upload(app, HEAD + [COLUMNS,
                row(1, 'Basmati Rice', '1006', '5%', 10, 'KG', '60.00', '', '600.00'), row(2, 'White Sugar', '1701', '5%', 40, 'KG', '50.00', '', '2,000.00'), row(3, 'Basmati Rice', '1006', '5%', 10, 'KG', '60.00', '', '600.00'),
                row('', 'Sub Total 1234', '', '', 60, '', '', '', '3,200.00'), row('', 'CGST 2.5%', '', '', '', '', '', '', '80.00'), row('', 'SGST 2.5%', '', '', '', '', '', '', '80.00'), row('', 'Grand Total', '', '', '', '', '', '', '3,360.00'),
                'Paid by UPI Ref 123456 2,000.00', 'UPI 123456789012 2,000.00', 'Cheque No 654321 dated 01/01/2027 1,000.00', 'Advance received vide receipt 4521 500.00', 'Previous Balance 1234 750.00', 'Total amount paid 3,500.00', 'Balance Due 1,435.00'])
            def draft = page.getAttribute('billDraft_dry')
            expect draft.lines*.rawName == ['Basmati Rice', 'White Sugar', 'Basmati Rice'], "lines: ${draft.lines*.rawName}"; expect draft.lines*.productId == [r, g, r], "products: ${draft.lines*.matchedProductName}"
            eq 3360, draft.billTotal, 'bill total'; expect draft.invoiceNumber == 'KM77', "number: ${draft.invoiceNumber}"; expect !draft.warnings.any { it.contains('come to') }, "warnings: ${draft.warnings}"
            expect((review(app, page) =~ /name="paidAmount"[^>]*value="0(\.0)?"/).find(), 'a payment was taken from the PDF')
            ok save(app, page); eq 3, transactions.count(), 'bills'; eq 120, stock(r), 'rice'; eq(-3360, net(s), 'all of it still owed')
        }
        check('BI-16') {
            s = ok(party('Krishna Mills', 'SUPPLIER', 0, [gstNumber: '27AAPFU0939F1ZV'])); ours()
            def soya = ok(product('Soya Refined Oil', 5, 0, 0, [hsnCode: '1507'])), small = ok(product('Mustard Oil 1 Ltr', 5, 0, 0, [hsnCode: '1514'])), crude = ok(product('Crude Palm', 5, 0, 0, [hsnCode: '1511']))
            def page = upload(app, HEAD + [COLUMNS, row(1, 'Soya Refined', '1507', '5%', 10, 'KG', '100.00', '', '1,000.00'), row(2, 'REF. SOYA OIL', '1507', '5%', 10, 'KG', '100.00', '', '1,000.00'),
                row(3, 'Mustard Oil 5 Ltr', '1514', '5%', 2, 'NOS', '700.00', '', '1,400.00'), row(4, 'Vanaspati', '1511', '5%', 1, 'KG', '100.00', '', '100.00'), row('', 'Grand Total', '', '', '', '', '', '', '3,675.00')])
            def draft = page.getAttribute('billDraft_dry'); expect draft.lines*.productId == [soya, soya, null, null], "products: ${draft.lines*.matchedProductName}"
            expect draft.lines[2].suggestedIds[0] == small && draft.lines[3].suggestedIds == [crude], "suggested: ${draft.lines*.suggestedIds}"
            def text = review(app, page); eq 4 + 5, text.count('data-search='), 'searchable lists, with those of the spare lines'; eq 3 * (4 + 5), text.count('data-name="') - 4, 'every product in every list'
            no({ save(app, page) }, 'two lines without a product'); no({ save(app, page, ['2.productId': small, '3.productId': crude]) }, '2 NOS as 2 KG'); ok save(app, page, ['2.productId': small, '2.right': true, '3.productId': crude]); eq 20, stock(soya), 'soya from both names'; eq 2, stock(small), 'picked by hand'
        }
        def metal = { s = ok(party('Krishna Mills', 'SUPPLIER', 0, [gstNumber: '27AAPFU0939F1ZV'])); ours(); r = ok(product('Palm Oil', 5, 0, 0, [hsnCode: '1511'])); g = ok(product('Sugar', 5, 0, 0, [hsnCode: '1701'])) }
        same('BI-17', {
            metal(); def page = upload(app, HEAD + [COLUMNS, row(1, 'Palm Oil', '1511', '5%', '1.500', 'MT', '90000.00', '', '1,35,000.00'), row(2, 'Sugar', '1701', '5%', 10, 'KG', '50.00', '25.00', '475.00'), row('', 'Grand Total', '', '', '', '', '', '', '1,42,248.75')]), told = null
            expect page.getAttribute('billDraft_dry').lines*.unit == ['MT', 'KG'], 'units'
            no({ told = save(app, page) }, '1.5 MT as 1.5 KG'); expect told.msg?.contains('1500 kg'), "message: ${told.msg}"
            no({ save(app, page, ['0.quantity': 1500, '0.rate': 90]) }, '1500 still called MT'); ok save(app, page, ['0.quantity': 1500, '0.rate': 90, '0.unit': 'kgs'])
        }, { metal(); ok buy(s, r, 1500, 90); ok buy(s, g, 10, 50, discount: 25) })
    } }
}
