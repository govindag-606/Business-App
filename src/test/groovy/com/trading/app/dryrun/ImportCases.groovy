package com.trading.app.dryrun

import com.trading.app.dto.BillDraftDTO
import com.trading.app.entity.ledger.TransactionType
import com.trading.app.security.TenantContext
import com.trading.app.service.BillLineItems
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import org.springframework.mock.web.MockHttpSession
import org.springframework.mock.web.MockMultipartFile
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders

import java.nio.file.Files
import java.nio.file.Paths
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/** Part P of docs/end-to-end-test-cases.txt: a bill read from a PDF, with one or more lines. */
class ImportCases {

    static List<Closure> parts() { [{ lines(it) }, { allOrNothing(it) }, { ImportReading.cases(it) }] }

    static final String RICE = '1 Basmati Rice 1006 5% 10 KG 60.00 600.00'
    static final String SUGAR = '2 White Sugar 1701 5% 40 KG 50.00 2,000.00'
    static final String SUGAR_MISREAD = '2 White Sugar 1701 5% 4 KG 50.00 2,000.00'      // 4 x 50 is not 2,000

    /** The draft as the reader makes it from these lines; products in the order of the lines, null = not found. */
    static MockHttpSession bill(DryRun app, String type, Long party, List<String> text, List<Long> products, Map more = [:]) {
        def lines = BillLineItems.extractLineItems(text)
        assert lines.size() == text.size()
        lines.eachWithIndex { line, i -> line.productId = products[i] }
        def session = new MockHttpSession()
        session.setAttribute('billDraft_dry', new BillDraftDTO([draftId: 'dry', direction: TransactionType.valueOf(type), partyId: party, lines: lines] + more))
        return session
    }

    private static int number = 0

    /** Sends the review page as shown, every line ticked, each time with a number of its own; change = 'line.field': value, null leaves the field out. */
    static Map save(DryRun app, MockHttpSession session, Map change = [:], Map more = [:]) {
        def draft = session.getAttribute('billDraft_dry') ?: session.getAttribute('kept')
        session.setAttribute('kept', draft)
        Map form = [direction: draft.direction, verified: true, invoiceNumber: "KM-${++number}", invoiceDate: app.today, paidAmount: 0]
        draft.lines.eachWithIndex { line, i ->
            [take: true, productId: line.productId, quantity: line.quantity, unit: line.unit, rate: line.rate, discount: line.discount].each { k, v -> form["lines[${i}].${k}" as String] = v }
        }
        change.each { k, v -> def (i, field) = k.tokenize('.'); form["lines[${i}].${field}" as String] = v }
        app.send('/transactions/import-bill/dry/commit', form + more, session)
    }
    static String review(DryRun app, MockHttpSession session, Map flash = [:]) {
        def request = MockMvcRequestBuilders.get('/transactions/import-bill/dry/review').session(session)
        flash.each { k, v -> request.flashAttr(k as String, v) }
        raw(app, request).response.contentAsString
    }
    /** The app forgets the firm when a request ends. */
    private static def raw(DryRun app, def request) { try { app.mvc.perform(request).andReturn() } finally { TenantContext.setUserId(app.firm) } }

    private static byte[] pdf(List<String> lines) {
        def out = new ByteArrayOutputStream()
        new PDDocument().withCloseable { doc ->
            def page = new PDPage(); doc.addPage(page)
            new PDPageContentStream(doc, page).withCloseable { c ->
                c.beginText(); c.setFont(new PDType1Font(Standard14Fonts.FontName.COURIER), 10); c.setLeading(16); c.newLineAtOffset(40, 740)
                lines.each { c.showText(it); c.newLine() }
                c.endText()
            }
            doc.save(out)
        }
        return out.toByteArray()
    }

    /** Uploads these lines as a PDF; the draft as the app read it, under the name the other helpers use. */
    static MockHttpSession upload(DryRun app, List<String> lines) {
        def session = new MockHttpSession(), paper = new MockHttpSession()
        def file = new MockMultipartFile('file', 'bill.pdf', 'application/pdf', pdf(lines))
        def url = raw(app, MockMvcRequestBuilders.multipart('/transactions/import-bill').file(file).session(session)).response.redirectedUrl
        def name = session.attributeNames.find { it.startsWith('billDraft_') }; assert name != null: "not read: ${url}"
        def draft = session.getAttribute(name as String); draft.draftId = 'dry'; draft.rawPdfBytes = null
        paper.setAttribute('billDraft_dry', draft)
        return paper
    }

    private static void lines(DryRun app) { app.with {
        Long s = null, b = null, r = null, g = null
        def shop = { s = ok(party('Krishna Mills', 'SUPPLIER')); b = ok(party('Ramesh Kirana', 'BUYER')); r = ok(product('Rice', 5, 100, 50)); g = ok(product('Sugar', 5, 100, 40)) }
        def booked = { transactions.findAll().collect { tx(it.id) }.toSorted { it.product.id } }
        check('BI-01') {
            shop(); ok save(app, bill(app, 'PURCHASE', s, [RICE, SUGAR], [r, g]), [:], [invoiceNumber: 'KM-9'])
            expect booked()*.product*.id == [r, g], "booked: ${booked()*.product*.name}"; eq 110, stock(r), 'rice'; eq 140, stock(g), 'sugar'
            booked().each { expect it.invoiceNumber == 'KM-9' && it.party.id == s && it.transactionDate.toLocalDate() == today, "${it.product.name}: number, party or date differs" }
            eq(-2730, net(s), 'we owe the supplier')
        }
        same('BI-02', { shop(); ok save(app, bill(app, 'PURCHASE', s, [RICE, SUGAR], [r, g]), [:], [paidAmount: 300]) },
                      { shop(); ok buy(s, r, 10, 60, paid: 300); ok buy(s, g, 40, 50) })
        check('BI-03') {
            shop(); def paper = bill(app, 'PURCHASE', s, [RICE, SUGAR_MISREAD], [r, g]), told = null
            no({ told = save(app, paper) }, 'sugar 4 x 50, the bill says 2000'); expect told.msg?.contains('Line 2 (White Sugar)') && told.msg.contains('2000.00'), "message: ${told.msg}"
            ok save(app, paper, ['1.quantity': 40]); eq 140, stock(g), 'sugar with the corrected quantity'
            no({ save(app, bill(app, 'PURCHASE', s, [SUGAR_MISREAD], [g])) }, 'the same on a bill with one line')
            no({ save(app, bill(app, 'PURCHASE', s, [SUGAR_MISREAD], [g]), ['0.quantity': 5]) }, 'corrected to another wrong quantity'); no({ save(app, bill(app, 'PURCHASE', s, [RICE], [r]), ['0.quantity': 1]) }, 'a right quantity changed by accident')
            ok save(app, bill(app, 'PURCHASE', s, [SUGAR_MISREAD], [g]), ['0.right': true]); eq 144, stock(g), 'ticked as right'
            ok save(app, bill(app, 'PURCHASE', s, [RICE.replace('600.00', '600.99')], [r])), 'less than a rupee apart'
            ok save(app, bill(app, 'PURCHASE', s, ['1 Basmati Rice 1006 5% 10 KG 60.00 600.00 15.00 15.00 630.00'], [r])), 'compared with the amount before GST'
        }
        check('BI-04') {
            shop(); def paper = bill(app, 'PURCHASE', s, [RICE, SUGAR], [r, null]), told = null
            no({ told = save(app, paper) }, 'sugar without a product'); expect told.msg?.contains('Line 2 (White Sugar)'), "message: ${told.msg}"
            no({ save(app, bill(app, 'PURCHASE', s, [RICE, SUGAR], [r, g]), ['1.quantity': null]) }, 'no quantity'); no({ save(app, bill(app, 'PURCHASE', s, [RICE, SUGAR], [r, g]), ['1.rate': 0]) }, 'no rate')
            no({ save(app, paper, ['0.take': null, '1.take': null]) }, 'every line unticked'); no({ save(app, paper, ['1.productId': 999999999L]) }, 'a product that does not exist')
            no({ save(app, paper, ['1.productId': g, '7.take': true, '7.productId': r, '7.quantity': 1, '7.rate': 1]) }, 'more lines than the page has')
            def saved = save(app, paper, ['1.take': null]); ok saved; expect saved.msg.contains('Line 2 (White Sugar)'), "left out without a word: ${saved.msg}"; eq 1, booked().size(), 'bills'
            ok save(app, bill(app, 'PURCHASE', s, [RICE, SUGAR], [r, null]), ['0.take': null, '1.productId': g]); eq 140, stock(g), 'only the second line, product picked by hand'
        }
        check('BI-18') {
            shop(); def paper = bill(app, 'PURCHASE', s, [RICE, SUGAR], [r, g]), told = null, riceBefore = stock(r), more = { Map change -> [take: true, productId: r, quantity: 3, rate: 20].plus(change).collectEntries { k, v -> ["2.${k}".toString(), v] } }
            no({ told = save(app, paper, more(productId: null)) }, 'an added line without a product'); expect told.msg?.contains('Line 3 (added by you)'), "message: ${told.msg}"; no({ save(app, paper, more(quantity: null)) }, 'without a quantity')
            expect review(app, paper).contains('id="addLine"'), 'the page has no button for it'
            def saved = save(app, paper, more([:])); ok saved; expect !saved.msg.contains('Left out'), "message: ${saved.msg}"; eq 3, booked().size(), 'bills'; eq riceBefore + 10 + 3, stock(r), 'rice of the read and of the added line'
        }
        check('BI-19') {
            ['PURCHASE', 'SALE'].each { type ->
                newFirm(); shop(); def who = type == 'SALE' ? b : s, before = transactions.findAll()*.id, pdf = [rawPdfBytes: new byte[9], rawPdfFilename: 'bill.pdf', rawPdfContentType: 'application/pdf']
                ok save(app, bill(app, type, who, [RICE, SUGAR], [r, g], pdf)); def rows = transactions.findAll()*.id - before, links = rows.collect { app.mvc.perform(MockMvcRequestBuilders.get("/transactions/${it}/invoice")).andReturn().response.getHeader('Location').tap { TenantContext.setUserId(app.firm) } }
                expect rows.size() == 2 && links[0] && links.toSet().size() == 1, "${type}: both products open the same paper: ${links}"; expect page('/transactions').model.transactions.findAll { it.id in rows }.every { it.hasPrimaryBill }, "${type}: the list knows it"
                ok save(app, bill(app, type, who, [RICE], [r])); def other = transactions.findAll()*.id.max(); expect !page('/transactions').model.transactions.find { it.id == other }.hasPrimaryBill, "${type}: another bill has no paper"
            }
        }
        check('BI-05') {
            shop(); def x = ok(sell(b, r, 10, 80)), paper = { bill(app, 'PURCHASE', s, [RICE], [r]) }
            no({ sell(b, r, 1.005, 80) }, 'new bill'); no({ edit(x, quantity: 9.999) }, 'changed bill'); no({ note('CREDIT', x, 1, qty: 0.001) }, 'returned goods')
            no({ sell(b, r, 1, 45.125) }, 'rate'); no({ sell(b, r, 1, 80, discount: 0.005) }, 'discount')
            def told = null; no({ told = save(app, paper(), ['0.quantity': 1.005]) }, 'imported bill'); expect told.msg?.contains('2 decimals'), "message: ${told.msg}"
            ok save(app, paper(), ['0.quantity': '12.340', '0.right': true]); eq 102.34, stock(r), '12.340 is 12.34'
        }
        check('BI-06') {
            shop(); def paper = bill(app, 'PURCHASE', s, [RICE, SUGAR_MISREAD], [r, g]), text = review(app, paper)
            expect([0, 1].every { i -> ['take', 'productId', 'quantity', 'rate'].every { text.contains("name=\"lines[${i}].${it}\"") } }, 'a line cannot be corrected on the page')
            expect !text.contains('one line'), 'the page still says one line'; eq 1, text.count('line-right"'), 'asked to confirm only the doubtful line'; eq 1 + 5, text.count('line-right d-none"'), 'the other line, until it is changed, and the spare ones'
            def flash = app.mvc.perform(MockMvcRequestBuilders.post('/transactions/import-bill/dry/commit').session(paper).param('direction', 'PURCHASE').param('verified', 'true').param('invoiceNumber', 'TYPED-1')
                .param('lines[0].take', 'true').param('lines[0].productId', "$r").param('lines[0].quantity', '7').param('lines[0].rate', '61.25')
                .param('lines[1].take', 'true').param('lines[1].productId', "$g").param('lines[1].quantity', 'abc')).andReturn().flashMap
            expect flash.error?.toString()?.contains('Line 2'), "message: ${flash.error}"; text = review(app, paper, flash.findAll { it.key != 'error' } as Map)
            expect text.contains('61.25') && text.contains('TYPED-1'), 'what was typed is lost after a refusal'
        }
    } }

    private static void allOrNothing(DryRun app) { app.with {
        Long s = null, b = null, r = null, g = null
        def shop = { s = ok(party('Krishna Mills', 'SUPPLIER')); b = ok(party('Ramesh Kirana', 'BUYER')); r = ok(product('Rice', 5, 100, 50)); g = ok(product('Sugar', 5, 30, 40)) }
        def together = { List<Closure<Map>> actions ->
            Long f = firm; def who = SecurityContextHolder.context.authentication, pool = Executors.newFixedThreadPool(actions.size())
            try {
                return pool.invokeAll(actions.collect { action -> { -> TenantContext.setUserId(f); SecurityContextHolder.context.authentication = who
                    try { action.call() } finally { TenantContext.clear(); SecurityContextHolder.clearContext() } } as Callable<Map> })*.get()
            } finally { pool.shutdown() }
        }
        check('BI-07') {
            shop(); def paper = bill(app, 'SALE', null, [RICE, SUGAR], [r, g]), asNew = [partyName: 'New Buyer', confirmNewParty: true, paidAmount: 100], told = null
            no({ told = save(app, paper, [:], asNew) }, 'only 30 sugar in stock, 40 on the bill'); expect told.msg?.contains('Line 2 (White Sugar)'), "message: ${told.msg}"
            ok save(app, paper, ['1.quantity': 30, '1.right': true], asNew), 'the same draft after the refusal'; eq 90, stock(r), 'rice'; eq 0, stock(g), 'sugar'; eq 2, transactions.count(), 'bills'
            expect parties.findAll().count { it.name == 'New Buyer' } == 1, 'the new party once'
        }
        check('BI-08') {
            shop(); def attached = { int size -> [rawPdfBytes: new byte[size], rawPdfFilename: 'bill.pdf', rawPdfContentType: 'application/pdf'] }
            no({ save(app, bill(app, 'PURCHASE', s, [RICE, SUGAR], [r, g], attached(6 * 1024 * 1024))) }, 'the file cannot be stored')
            ok save(app, bill(app, 'PURCHASE', s, [RICE, SUGAR], [r, g], attached(10)))
            def files = jdbc.queryForList('SELECT TRANSACTION_ID, STORAGE_PATH FROM DOCUMENT WHERE FIRM_ID = ?', firm)
            expect files.size() == 1 && tx(files[0].TRANSACTION_ID).product.id == r, "the PDF belongs on the first line: ${files}"
            files.each { expect Files.deleteIfExists(Paths.get(it.STORAGE_PATH)), 'file not on the disk'; Files.deleteIfExists(Paths.get(it.STORAGE_PATH).parent) }
        }
        check('BI-09') {
            shop()
            5.times { int n ->
                def paper = bill(app, 'PURCHASE', s, [RICE, SUGAR], [r, g]), both = together([{ save(app, paper) }, { save(app, paper) }])
                expect both.count { it.ok } == 1, "round ${n}: saved ${both.count { it.ok }} times"; eq 2 * (n + 1), transactions.count(), 'bills'
                def second = both.find { !it.ok }; expect second == null || second.msg?.contains('bill list'), "message: ${second?.msg}"
            }
            def paper = bill(app, 'PURCHASE', s, [RICE, SUGAR], [r, g]); ok save(app, paper); def told = null
            no({ told = save(app, paper) }, 'a second click after the first was done'); expect told.msg?.contains('bill list'), "message: ${told.msg}"
        }
        check('BI-11') {
            def rateOf = { String line -> BillLineItems.extractLineItems([line])[0].gstRate }
            eq 12, rateOf('1 Rice 1006 10 KG 60.00 600.00 6% 36.00 6% 36.00 672.00'), 'CGST and SGST side by side'; eq 12, rateOf('1 Rice 1006 10 KG 60.00 600.00 0% 0.00 6% 36.00 6% 36.00 672.00'), 'IGST 0 in front'
            eq 18, rateOf('1 Rice 1006 (18%) 10 KG 60.00 600.00 18% 108.00 708.00'), 'one rate printed twice'
            eq 18, rateOf('1 Rice 1006 (18%) 10 KG 60.00 600.00 18%'), 'twice, without a total'; eq 12, rateOf('1 Rice 1006 10 KG 60.00 600.00 6% 36.00 6% 36.00'), 'CGST and SGST without a total'
            eq 5, rateOf('1 Rice 1006 5% 10 KG 60.00 600.00 5%'), 'a discount of 5 beside GST of 5'; eq 5, rateOf('1 Rice 1006 10 KG 60.00 600.00 2.5% 15.00 2.5% 15.00 630.00'), 'two times 2.5'
            shop(); ok send('/settings', [firmName: 'Dry Run Traders', ownerName: 'Ramesh', overdueThresholdDays: 30, gstNumber: '09AAAAA0000A1Z0']); jdbc.update('UPDATE PRODUCT SET HSN_CODE = ? WHERE ID = ?', '1006', r)
            def paper = upload(app, ['TAX INVOICE', 'Krishna Mills', 'GSTIN: 27AAPFU0939F1ZV', 'Invoice No: KM-77', 'Bill To', 'Dry Run Traders', 'GSTIN: 09AAAAA0000A1Z0', RICE.replace('5%', '12%')])
            def draft = paper.getAttribute('billDraft_dry'); expect draft.lines.size() == 1 && draft.lines[0].productId == r, "lines: ${draft.lines*.rawName}"
            eq 12, draft.lines[0].gstRate, 'GST as printed, the product has 5'
            def saved = save(app, paper, ['0.gstRate': draft.lines[0].gstRate], [confirmNewParty: true, partyName: 'Krishna Mills', partyGstin: draft.partyGstin]); ok saved; expect saved.msg.contains('12') && saved.msg.contains('differs'), "no word about the GST: ${saved.msg}"
        }
        check('BI-12') {
            shop(); def day = app.today.minusDays(1), asNew = { String who -> [partyName: who, confirmNewParty: true, openingBalance: 1000, invoiceDate: day] }
            ok save(app, bill(app, 'SALE', null, [RICE], [r]), [:], asNew('Old Customer')); eq 1630, net(parties.findAll().find { it.name == 'Old Customer' }.id), 'the customer owes 1,000 from before + 630'
            ok save(app, bill(app, 'PURCHASE', null, [RICE], [r]), [:], asNew('Old Supplier')); eq(-1630, net(parties.findAll().find { it.name == 'Old Supplier' }.id), 'we owe 1,000 from before + 630')
            no({ save(app, bill(app, 'SALE', null, [RICE], [r]), [:], asNew('Old Customer')) }, 'an amount from before for a party that is there already')
            expect jdbc.queryForList('SELECT PAYMENT_DATE FROM CASH_PAYMENT WHERE FIRM_ID = ?', java.sql.Date, firm)*.toLocalDate() == [day, day], 'dated with the bill'
            [[type: 'PURCHASE', party: b, kind: 'BUYER'], [type: 'SALE', party: s, kind: 'SUPPLIER']].each { c ->
                def told = null; no({ told = save(app, bill(app, c.type as String, c.party as Long, [RICE], [r])) }, "${c.type} with a ${c.kind}"); expect told.msg?.contains("saved as ${c.kind}"), "message: ${told.msg}"
            }
        }
        check('BI-10') {
            shop(); def x = ok(sell(b, r, 1, 80))
            10.times { int n -> together([{ save(app, bill(app, 'PURCHASE', s, [SUGAR.replace('2 W', '1 W'), RICE.replace('1 B', '2 B')], [g, r])) }, { edit(x, productId: n % 2 ? r : g) }]).each { ok it } }
        }
    } }
}
