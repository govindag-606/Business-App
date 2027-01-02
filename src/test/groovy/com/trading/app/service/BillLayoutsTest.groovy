package com.trading.app.service

import com.trading.app.dto.BillDraftDTO
import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import org.junit.jupiter.api.Test

/** The layouts Indian bills usually have, drawn as PDFs: other order, other wording, other columns, same goods read. All names and numbers are made up. */
class BillLayoutsTest {

    private static final String FIRM = '09AAAAA0000A1Z0'
    private static final PDType1Font FONT = new PDType1Font(Standard14Fonts.FontName.HELVETICA)

    /** Each page: rows of [x: text]; x > 0 starts there, x < 0 ends there (figures stand to the right). 14 points between rows, 8 point letters. */
    private static BillDraftDTO read(List<List<Map<Integer, String>>> pages) {
        def out = new ByteArrayOutputStream()
        new PDDocument().withCloseable { doc ->
            pages.each { rows ->
                def page = new PDPage(); doc.addPage(page)
                new PDPageContentStream(doc, page).withCloseable { c ->
                    rows.eachWithIndex { row, i -> row.each { x, text ->
                        c.beginText(); c.setFont(FONT, 8); c.newLineAtOffset((x > 0 ? x : -x - FONT.getStringWidth(text) / 1000 * 8) as float, 760 - 14 * i as float); c.showText(text); c.endText()
                    } }
                }
            }
            doc.save(out)
        }
        return Loader.loadPDF(out.toByteArray()).withCloseable { BillTextParser.parse(BillRows.pages(it), FIRM) }
    }

    private static final List<Map<Integer, String>> HEAD = [
        [250: 'TAX INVOICE'], [30: 'Krishna Mills', 330: 'Invoice No.', 450: 'Dated'], [30: '12/4, Station Road', 330: 'KM/26-27/77', 450: '1-Jan-27'], [30: 'GSTIN/UIN: 27AAPFU0939F1ZV', 330: 'Delivery Note'],
        [30: 'Buyer (Bill to)', 330: 'Dispatch Doc No. 4455', 450: '31-Dec-26'], [30: 'Demo Traders'], [30: 'GSTIN/UIN: 09AAAAA0000A1Z0'], [:]]
    private static final List<Map<Integer, String>> PAID = [
        [30: 'Paid by UPI Ref 123456', (-570): '2,000.00'], [30: 'Advance received vide receipt 4521', (-570): '500.00'], [30: 'Balance Due', (-570): '1,435.00'], [30: 'Bank A/c No 12345678'], [30: 'Cheque No 654321', (-570): '1,000.00']]

    private static void expect(BillDraftDTO bill, List<List> wanted, def total) {
        def got = bill.lines.collect { [it.rawName, it.hsn, it.quantity, it.unit, it.rate, it.discount, it.taxable, it.gstRate] }
        def same = { a, b -> a instanceof Number && b instanceof Number ? (a as BigDecimal).compareTo(b as BigDecimal) == 0 : a == b }
        assert got.size() == wanted.size(): "lines: ${got}, notes: ${bill.warnings}"
        wanted.eachWithIndex { line, i -> line.eachWithIndex { value, j -> assert same(got[i][j], value): "line ${i + 1}, ${['name', 'hsn', 'quantity', 'unit', 'rate', 'discount', 'before GST', 'GST %'][j]}: ${got[i]}" } }
        assert bill.lines.every { it.workedOut && !it.doubtful }
        assert same(bill.billTotal, total): "total ${bill.billTotal}"
        assert bill.invoiceNumber == 'KM/26-27/77' && bill.invoiceDate.toString() == '2027-01-01' && bill.partyName == 'Krishna Mills' && bill.direction.name() == 'PURCHASE'
    }

    @Test
    void tally() {
        expect read([HEAD + [
            [30: 'Sl', 90: 'Description of Goods', 230: 'HSN/SAC', 290: 'Quantity', 350: 'Rate', 400: 'per', 430: 'Disc. %', 520: 'Amount'], [30: 'No.'],
            [32: '1', 50: 'Soya Refined Oil 15 KG Tin', 232: '15079010', (-325): '100.000 Tin', (-385): '1,950.00', 400: 'Tin', (-570): '1,95,000.00'],
            [32: '2', 50: 'Palm Oil Loose', 232: '15119020', (-325): '34,930.000 Kg', (-385): '1,430.00', 400: '10 Kg', (-570): '49,94,990.00'],
            [32: '3', 50: 'Basmati Rice', 232: '1006', (-325): '12.500 Kg', (-385): '60.00', 400: 'Kg', (-450): '10 %', (-570): '675.00'],
            [60: 'Output IGST 5%', (-385): '5', 400: '%', (-570): '2,59,533.25'], [60: 'Less :   Round Off', (-570): '(-)0.25'],
            [150: 'Total', (-570): 'Rs. 54,50,198.00'], [30: 'Amount Chargeable (in words)'],
            [30: 'HSN/SAC', 330: 'Taxable', 420: 'IGST', 520: 'Total'], [330: 'Value', 400: 'Rate', 450: 'Amount', 520: 'Tax Amount'],
            [30: '15079010', (-360): '1,95,000.00', (-420): '5%', (-480): '9,750.00', (-570): '9,750.00'], [30: '15119020', (-360): '49,94,990.00', (-420): '5%', (-480): '2,49,749.50', (-570): '2,49,749.50'],
            [30: '1006', (-360): '675.00', (-420): '5%', (-480): '33.75', (-570): '33.75'], [30: 'Total', (-360): '51,90,665.00', (-480): '2,59,533.25', (-570): '2,59,533.25']] + PAID]),
            [['Soya Refined Oil 15 KG Tin', '15079010', 100, 'TIN', 1950, 0, 195000, 5], ['Palm Oil Loose', '15119020', 34930, 'KG', 143, 0, 4994990, 5], ['Basmati Rice', '1006', 12.5, 'KG', 60, 75, 675, 5]], 5450198
    }

    @Test
    void busy() {
        expect read([HEAD + [
            [30: 'S.N.', 60: 'Description of Goods', 240: 'HSN/SAC', (-350): 'Qty.', 360: 'Unit', (-450): 'Price', (-570): 'Amount(Rs.)'], [240: 'Code'],
            [30: '1.', 60: 'Soya Refined', 240: '1507', (-350): '40.00', 360: 'Kgs.', (-450): '130.00', (-570): '5,200.00'], [60: '(Loose)'],
            [30: '2.', 60: 'Cash Box', 240: '8303', (-350): '2.00', 360: 'Pcs.', (-450): '450.00', (-570): '900.00'],
            [30: '3.', 60: 'Soya Refined', 240: '1507', (-350): '40.00', 360: 'Kgs.', (-450): '130.00', (-570): '5,200.00'],
            [(-570): '11,300.00'], [60: 'Add : CGST', 240: '@ 2.50 %', (-570): '282.50'], [60: 'Add : SGST', 240: '@ 2.50 %', (-570): '282.50'],
            [60: 'Grand Total', (-350): '82.00', (-570): '11,865.00']] + PAID]),
            [['Soya Refined', '1507', 40, 'KG', 130, 0, 5200, 5], ['Cash Box', '8303', 2, 'PCS', 450, 0, 900, 5], ['Soya Refined', '1507', 40, 'KG', 130, 0, 5200, 5]], 11865
    }

    @Test
    void margWithMrpBatchAndDiscount() {
        expect read([HEAD + [
            [30: 'Sn', 50: 'Product Name', 150: 'Pack', 185: 'HSN', 220: 'Batch', 260: 'Exp', (-315): 'MRP', (-345): 'Qty', (-375): 'Free', (-415): 'Rate', (-450): 'Dis%', (-490): 'GST%', (-570): 'Amount'],
            [30: '1', 50: 'Sugar Free Gold', 150: '100', 185: '2106', 220: 'B4455', 260: '12/28', (-315): '320.00', (-345): '12', (-375): '1', (-415): '250.00', (-450): '5.00', (-490): '18.00', (-570): '2850.00'],
            [30: '2', 50: 'Glucose D', 150: '500', 185: '1702', 220: '900012', 260: '06/28', (-315): '60.00', (-345): '20', (-375): '0', (-415): '45.00', (-450): '0.00', (-490): '5.00', (-570): '900.00'],
            [300: 'Sub Total', (-570): '3750.00'], [300: 'SGST', (-570): '279.00'], [300: 'CGST', (-570): '279.00'], [300: 'GRAND TOTAL', (-570): '4308.00']] + PAID]),
            [['Sugar Free Gold', '2106', 12, null, 250, 150, 2850, 18], ['Glucose D', '1702', 20, null, 45, 0, 900, 5]], 4308
    }

    @Test
    void vyaparAmountWithGst() {
        expect read([HEAD + [
            [30: '#', 50: 'Item name', 190: 'HSN/ SAC', (-290): 'Quantity', 300: 'Unit', (-380): 'Price/ Unit(Rs)', (-430): 'Discount(Rs)', (-490): 'GST(Rs)', (-570): 'Amount(Rs)'],
            [30: '1', 50: 'Mustard Oil 1 Ltr', 190: '1514', (-290): '24', 300: 'Btl', (-380): '150.00', (-430): '100.00', (-490): '175.00 (5%)', (-570): '3,675.00'],
            [30: '2', 50: 'Receipt Book', 190: '4820', (-290): '10', 300: 'Pcs', (-380): '50.00', (-430): '0.00', (-490): '60.00 (12%)', (-570): '560.00'],
            [50: 'Total', (-290): '34', (-430): '100.00', (-490): '235.00', (-570): '4,235.00'], [330: 'Received', (-570): '2,000.00'], [330: 'Balance', (-570): '2,235.00']]]),
            [['Mustard Oil 1 Ltr', '1514', 24, 'BOTTLE', 150, 100, 3500, 5], ['Receipt Book', '4820', 10, 'PCS', 50, 0, 500, 12]], 4235
    }

    @Test
    void zohoCgstAndSgstColumns() {
        expect read([HEAD + [
            [(-400): 'CGST', (-480): 'SGST'], [30: '#', 50: 'Item & Description', 200: 'HSN/SAC', (-290): 'Qty', (-340): 'Rate', (-375): '%', (-410): 'Amt', (-450): '%', (-490): 'Amt', (-570): 'Amount'],
            [30: '1', 50: 'Tin Container', 200: '73102110', (-290): '500.00', (-340): '30.00', (-375): '9%', (-410): '1,350.00', (-450): '9%', (-490): '1,350.00', (-570): '15,000.00'], [50: 'Empty tin'],
            [30: '2', 50: 'Wheat Flour', 200: '1101', (-290): '10.00', (-340): '42.50', (-375): '2.5%', (-410): '10.63', (-450): '2.5%', (-490): '10.63', (-570): '425.00'],
            [400: 'Sub Total', (-570): '15,425.00'], [400: 'Total', (-570): '18,146.26'], [400: 'Payment Made', (-570): '(-) 2,000.00'], [400: 'Balance Due', (-570): '16,146.26']]]),
            [['Tin Container', '73102110', 500, null, 30, 0, 15000, 18], ['Wheat Flour', '1101', 10, null, 42.5, 0, 425, 5]], 18146.26
    }

    @Test
    void onlineShopWithTheHsnBelowTheName() {
        expect read([HEAD + [
            [30: 'Sl.', 60: 'Description', (-280): 'Unit', (-310): 'Qty', (-370): 'Net', (-410): 'Tax', (-450): 'Tax', (-500): 'Tax', (-570): 'Total'], [30: 'No', (-280): 'Price', (-370): 'Amount', (-410): 'Rate', (-450): 'Type', (-500): 'Amount', (-570): 'Amount'],
            [30: '1', 60: 'Steel Bottle 750 ml', (-280): '400.00', (-310): '3', (-370): '1,200.00', (-410): '18%', (-450): 'IGST', (-500): '216.00', (-570): '1,416.00'], [60: 'HSN: 73239390'],
            [30: '2', 60: 'Green Tea 250 g', (-280): '200.00', (-310): '1', (-370): '200.00', (-410): '5%', (-450): 'IGST', (-500): '10.00', (-570): '210.00'], [60: 'HSN: 0902'],
            [30: 'TOTAL:', (-500): '226.00', (-570): '1,626.00']] + PAID]),
            [['Steel Bottle 750 ml', '73239390', 3, null, 400, 0, 1200, 18], ['Green Tea 250 g', '0902', 1, null, 200, 0, 200, 5]], 1626
    }

    @Test
    void plainBillWithoutHsnAndPaise() {
        expect read([HEAD + [
            [30: 'S.No', 70: 'Particulars', (-330): 'Rate', (-420): 'Qty', (-570): 'Amount'],
            [30: '1', 70: 'Chana Dal', (-330): '85', (-420): '20', (-570): '1700'], [30: '2', 70: 'Moong Dal', (-330): '110', (-420): '15 kg', (-570): '1650'],
            [70: 'Total', (-420): '35', (-570): '3350']] + PAID]),
            [['Chana Dal', null, 20, null, 85, 0, 1700, null], ['Moong Dal', null, 15, 'KG', 110, 0, 1650, null]], 3350
    }

    @Test
    void nameOverTheFiguresAndTwoQuantities() {
        expect read([HEAD + [
            [30: 'Sr.', 60: 'Contract', 160: 'Description of Goods', 275: 'HSN', (-340): 'Qty', (-380): 'Bag', 395: 'Wgt', 430: 'UOM', 465: 'Rate', (-570): 'Total Amount'], [30: 'No.', 60: 'No.', 185: '(BATCH)', 275: 'Code', (-380): 'Qty', 395: '(kg)', 463: '(Per UOM)'], [:],
            [155: 'Crude Soya Oil'], [30: '1', 45: '4001700777', 267: '15079010', (-340): '34.980', (-380): '0', (-421): '34980.00', 434: 'MT', (-495): '143500.00', (-570): '5019630.00'], [178: '(0000010130)'],
            [221: 'Total', (-340): '34.980', (-421): '34980.00', (-570): '5019630.00'], [428: 'IGST', (-570): '250981.50'], [425: 'Invoice Total', (-570): '5270611.50'],
            [30: 'HSN Code', 90: 'Taxable Value', 380: 'IGST Rate', 420: 'Amount', (-570): 'Total'], [30: '15079010', 94: '5019630.00', 378: '5.00', 418: '250981.50', (-570): '5270611.50']]]),
            [['Crude Soya Oil', '15079010', 34.98, 'MT', 143500, 0, 5019630, 5]], 5270611.5
    }

    @Test
    void goodsOnTwoPagesThenACopy() {
        def heading = [30: 'S.N.', 60: 'Description of Goods', 240: 'HSN Code', (-350): 'Qty', 360: 'Unit', (-450): 'Rate', (-570): 'Amount'] as Map<Integer, String>
        def row = { int n -> [30: "${n}" as String, 60: "Spice ${('A'..'Z')[n - 1]}lpha" as String, 240: '0910', (-350): "${n}.00" as String, 360: 'Kg', (-450): '100.00', (-570): "${n * 100}.00" as String] as Map<Integer, String> }
        def first = HEAD + [heading] + (1..20).collect(row) + [[400: 'Carried forward', (-570): '21,000.00']], second = HEAD + [heading, [400: 'Brought forward', (-570): '21,000.00']] + (21..26).collect(row) + [[400: 'IGST 5%', (-570): '1,755.00'], [400: 'Grand Total', (-570): '36,855.00']]
        def wanted = (1..26).collect { ["Spice ${('A'..'Z')[it - 1]}lpha" as String, '0910', it, 'KG', 100, 0, it * 100, 5] }
        expect read([first, second]), wanted, 36855
        expect read([first, second, first, second]), wanted, 36855
    }

    private static final Map<Integer, String> COLUMNS = [30: 'Sl', 60: 'Description', 200: 'HSN', (-300): 'Qty', (-380): 'Rate', (-520): 'Amount']
    private static Map<Integer, String> row(int n, String name, String quantity, String rate, String amount, Map<Integer, String> more = [:]) { ([30: "$n" as String, 60: name, 200: '1006', (-300): quantity, (-380): rate, (-520): amount] as Map<Integer, String>) + more }
    /** Each line in short: quantity, unit, rate, discount, before GST; "?" when the page asks about it. */
    private static List<String> lines(BillDraftDTO bill) { bill.lines.collect { [it.quantity, it.unit, it.rate, it.discount, it.taxable].collect { it instanceof BigDecimal ? com.trading.app.util.UnitOfMeasure.plain(it) : it }.join(' ') + (it.doubtful ? ' ?' : '') } }

    @Test
    void otherColumnsAndUnits() {
        def one = { Map<Integer, String> heading, Map<Integer, String> line -> lines(read([HEAD + [heading, line]])) }
        def first = [30: 'Sl', 60: 'Description', 200: 'HSN'] as Map<Integer, String>, goods = [30: '1', 60: 'Sugar', 200: '1701'] as Map<Integer, String>
        assert one(first + [(-260): 'Qty', (-320): 'Rate', (-370): 'Disc %', (-420): 'CD %', (-520): 'Amount'], goods + [(-260): '10 PCS', (-320): '100.00', (-370): '10', (-420): '5', (-520): '855.00']) == ['10 PCS 100 145 855'], 'two discounts'
        assert one(first + [(-260): 'Qty', (-320): 'Rate', (-370): 'Disc', (-520): 'Amount'], goods + [(-260): '40 KG', (-320): '50.00', (-370): '5.00', (-520): '1,800.00']) == ['40 KG 50 200 1800'], 'discount for each KG'
        assert one(first + [(-270): 'No of Bags', (-340): 'Weight', (-420): 'Rate', (-520): 'Amount'], goods + [(-270): '50', (-340): '2,500.000 KG', (-420): '2,250.00', (-520): '1,12,500.00']) == ['50 BAG 2250 0 112500'], 'rate for a bag'
        assert one(first + [(-270): 'Qty', (-340): 'Weight', (-420): 'Rate', (-520): 'Amount'], goods + [(-270): '50 Bags', (-340): '2,500.000', (-420): '45.00', (-520): '1,12,500.00']) == ['2500 null 45 0 112500 ?'], 'unit of the weight not printed'
        assert one(first + [(-270): 'Qty', (-340): 'Rate/Qtl', (-520): 'Amount'], goods + [(-270): '2,500 KG', (-340): '2,400.00', (-520): '60,000.00']) == ['2500 KG 24 0 60000'], 'rate for a quintal'
        assert one(first + [(-270): 'Qty', (-340): 'Rate', 360: 'per', (-520): 'Amount'], goods + [(-270): '100 KG', (-340): '1,435.55', 360: '10 KG', (-520): '14,355.50']) == ['100 KG 143.56 0.5 14355.5'], 'rate with three decimals'
        assert one(first + [(-270): 'Qty', (-340): 'Rate (incl. tax)', (-410): 'Taxable Value', (-450): 'GST %', (-530): 'Total'], goods + [(-270): '10 KG', (-340): '105.00', (-410): '1,000.00', (-450): '5%', (-530): '1,050.00']) == ['10 KG 100 0 1000'], 'rate with GST in it'
        assert one([60: 'Description', (-300): 'Qty', (-380): 'Rate', (-520): 'Amount'], [60: 'Basmati Rice', (-300): '10 KG', (-380): '60.00', (-520): '600.00']) == ['10 KG 60 0 600'], 'quantity left of its heading'
        assert one([60: 'Goods'], [30: '1', 60: 'Basmati Rice', 200: '1006', (-300): '60.00', (-350): '10', (-520): '600.00']) == ['10 null 60 0 600 ?'], 'no heading, rate first'
    }

    /** The amount before the discount often has a column of its own. */
    @Test
    void amountBeforeAndAfterTheDiscount() {
        def first = [30: 'Sl', 60: 'Description', 180: 'HSN', (-240): 'Qty', (-290): 'Rate'] as Map<Integer, String>, goods = [30: '1', 60: 'Tea', 180: '0902', (-240): '10 PCS', (-290): '100.00'] as Map<Integer, String>
        [[[(-350): 'Amount', (-400): 'Disc', (-460): 'Taxable Value', (-490): 'GST %', (-560): 'Total'], [(-350): '1,000.00', (-400): '100.00', (-460): '900.00', (-490): '18', (-560): '1,062.00'], 1062],
         [[(-350): 'Amount', (-400): 'Disc', (-500): 'Net Amount'], [(-350): '1,000.00', (-400): '100.00', (-500): '900.00'], 900],
         [[(-350): 'Gross Amt', (-400): 'Disc %', (-500): 'Taxable'], [(-350): '1,000.00', (-400): '10', (-500): '900.00'], 900],
         [[(-350): 'Amount', (-400): 'Disc', (-440): 'GST %', (-560): 'Total'], [(-350): '1,000.00', (-400): '100.00', (-440): '18', (-560): '1,062.00'], 1062]].each { heading, line, total ->
            def bill = read([HEAD + [first + (heading as Map), goods + (line as Map), [60: 'Total', (-560): "${total}.00" as String]]])
            assert lines(bill) == ['10 PCS 100 100 900'] && bill.billTotal == total: heading
        }
        // the rate is the price after the discount: not taken off again, however small the line
        def net = [30: 'Sl', 55: 'Description', 170: 'HSN', (-230): 'MRP', (-265): 'Qty', (-310): 'Disc %', (-360): 'Rate', (-420): 'Amount', (-470): 'GST %', (-560): 'Net Amount'] as Map<Integer, String>
        [['100.00', '2', '5.00', '95.00', '190.00', '5', '199.50', '2 null 95 0 190'], ['100.00', '1', '10.00', '90.00', '90.00', '12', '100.80', '1 null 90 0 90'], ['99.99', '2', '5.00', '94.99', '189.98', '5', '199.48', '2 null 94.99 0 189.98']].each { v ->
            assert lines(read([HEAD + [net, [30: '1', 55: 'Tea', 170: '0902', (-230): v[0], (-265): v[1], (-310): v[2], (-360): v[3], (-420): v[4], (-470): v[5], (-560): v[6]]]])) == [v[7]]
        }
        assert lines(read([HEAD + [net, [30: '1', 55: 'Tea', 170: '0902', (-265): '3', (-310): '5', (-360): '33.50', (-470): '5', (-560): '100']]]))[0].endsWith('?'), 'before or after the discount cannot be told'
        def list = read([HEAD + [[60: 'Description', 180: 'HSN', (-240): 'Qty', (-300): 'List Price', (-360): 'Discount', (-420): 'Price', (-520): 'Amount'], [60: 'Tea', 180: '0902', (-240): '10.00 Pcs', (-300): '100.00', (-360): '10.00 %', (-420): '90.00', (-520): '900.00']]])
        assert list.lines[0].taxable == 900.0G && list.lines[0].gstRate == null
    }

    @Test
    void onlyGoodsAndAllOfThem() {
        def under = read([HEAD + [COLUMNS, row(1, 'Sugar', '10 KG', '50.00', '500.00'), [60: 'Grand Total', (-520): '500.00'], [30: '1', 60: 'PhonePe', 200: '4521', (-520): '200.00'],
            [60: 'Less Empty tins returned', (-300): '5 PCS', (-380): '20.00', (-520): '100.00'], [60: 'Instalments', (-300): '12', (-380): '500.00', (-520): '6,000.00']]])
        assert lines(under) == ['10 KG 50 0 500'] && ['PhonePe', 'Empty tins', 'Instalments'].every { word -> under.warnings.any { it.contains(word) } }: under.warnings
        def twice = read([HEAD + [COLUMNS, row(1, 'Sugar', '10 KG', '50.00', '500.00'), [60: 'Challan 2'], row(1, 'Sugar', '10 KG', '50.00', '500.00'), [60: 'Grand Total', (-520): '1,000.00']]])
        assert twice.lines.size() == 2 && twice.warnings.any { it.contains('twice') }
        def copy = read([HEAD + [COLUMNS, row(1, 'Sugar', '10 KG', '50.00', '500.00'), [60: 'Total', (-520): '500.00'], [60: 'DUPLICATE'], COLUMNS, row(1, 'Sugar', '10 KG', '50.00', '500.00'), [60: 'Total', (-520): '500.00']]])
        assert copy.lines.size() == 1
        def pages = read([HEAD + [COLUMNS, row(1, 'Rice', '10 KG', '60.00', '600.00')], [COLUMNS, row(2, 'Sugar', '40 KG', '50.00', '2,000.00'), row(4, 'Palm Oil', '10 KG', '140.00', '1,330.00'), [60: 'Grand Total', (-520): '3,930.00']]])
        assert lines(pages) == ['10 KG 60 0 600', '40 KG 50 0 2000', '10 KG 140 0 1330 ?'] && pages.warnings.any { it.startsWith('Line 3 of the bill') }: pages.warnings
        def doubtful = read([HEAD + [COLUMNS, row(1, 'Rice', '10 KG', '60.00', '600.00', [30: ''])], [COLUMNS, row(2, 'Soap', '10 PCS', '20.00', '150.00', [30: '']), [60: 'Grand Total', (-520): '750.00']]])
        assert lines(doubtful) == ['10 KG 60 0 600', '10 PCS 20 0 150 ?']
        def marg = read([HEAD + [[(-50): 'Qty', (-80): 'Free', 100: 'Product', 200: 'HSN', (-380): 'Rate', (-520): 'Amount'], [(-50): '10', (-80): '2', 100: 'Crocin Tab', 200: '3004', (-380): '20.00', (-520): '200.00']]])
        assert lines(marg) == ['10 null 20 0 200'] && marg.lines[0].rawName == 'Crocin Tab' && marg.warnings == ['Free goods (2) are not in the quantity: 10 2 Crocin Tab 3004 20.00 200.00']
        ['Qty', 'Qty+Free', 'Billed + Free', 'Qty. + Free', 'Qty (incl. Free)', 'Qty / Free', 'Qty(Free)', 'Qty + Scheme'].each { title -> marg = read([HEAD + [[(title == 'Qty' ? -50 : 30): title, 100: 'Product', 200: 'HSN', (-380): 'Rate', (-520): 'Amount'], [(-50): '10+2', 100: 'Crocin Tab', 200: '3004', (-380): '20.00', (-520): '200.00']]])
            assert lines(marg) == ['10 null 20 0 200'] && marg.warnings == ['Free goods (2) are not in the quantity: 10+2 Crocin Tab 3004 20.00 200.00']: title
        }
        assert lines(read([HEAD + [COLUMNS, row(1, 'Palm Oil', '34.98', '52,000.00', '18,18,960.00'), [60: 'Loose', (-300): 'MT']]])) == ['34.98 MT 52000 0 1818960'], 'the unit stands below the quantity'
        assert lines(read([HEAD + [COLUMNS + [(-440): 'GST'], row(1, 'Palm Oil', '34.98', '52,000.00', '18,18,960.00', [(-440): '90,948.00']), [(-300): 'MT', (-440): '5%']]])) == ['34.98 MT 52000 0 1818960']
        def wide = [60: 'Description', (-330): 'Qty', (-400): 'Rate', (-520): 'Amount'] as Map<Integer, String>
        assert lines(read([HEAD + [wide, [60: 'Surf Excel washing powder jumbo family', (-330): '10', (-400): '400.00', (-520): '4,000.00'], [60: 'Hindustan Unilever Limited washing powder in new packs of 500 GM']]])) == ['10 null 400 0 4000'], 'a unit in the name is not the one of the quantity'
        ['10 + 2', '10+ 2', '10 +2'].each { both -> assert read([HEAD + [COLUMNS, row(1, 'Soap', both, '20.00', '200.00')]]).with { lines(it) == ['10 null 20 0 200'] && it.warnings[0].startsWith('Free goods (2)') }: both }
        ['10 / 2', '10/2', '10 (2)', '10(2)', '10+2'].each { both -> assert read([HEAD + [COLUMNS + [(-300): 'Qty / Free'], row(1, 'Soap', both, '20.00', '200.00')]]).with { lines(it) == ['10 null 20 0 200'] && it.warnings[0].startsWith('Free goods (2)') }: both }
        assert read([HEAD + [COLUMNS + [(-300): 'Qty + Scheme'], row(1, 'Soap', '2 PCS', '20.00', '200.00', [(-270): '10'])]]).with { lines(it) == ['10 PCS 20 0 200'] && it.warnings[0].startsWith('Free goods (2)') }
        ['1,000 / 20', '1,000+20', '1,000 (20)', '1,000   20'].each { both -> assert read([HEAD + [COLUMNS + [(-300): 'Qty / Free'], row(1, 'Soap', both, '20.00', '20,000.00')]]).with { lines(it) == ['1000 null 20 0 20000'] && it.warnings[0].startsWith('Free goods (20)') }: both }
        assert read([HEAD + [COLUMNS, row(1, 'Soap', '1,000 + 1,100', '20.00', '20,000.00')]]).with { lines(it) == ['1000 null 20 0 20000'] && it.warnings[0].startsWith('Free goods (1100)') }
        [['Qty', '10 PCS + 2'], ['Qty', '10 + 2 PCS'], ['Qty', '10+2 PCS'], ['Qty', '10 PCS+2'], ['Qty', '10PCS+2PCS'], ['Qty', '10 PCS + 2 PCS Free'], ['Qty', '10 PCS + 2 PCS'], ['Qty / Free', '10 PCS+2'], ['Qty / Free', '10PCS + 2PCS'], ['Qty / Free', '10PCS/2'], ['Qty / Free', '10 PCS (2)'], ['Qty / Free', '10 PCS / 2'], ['Qty / Free', '10 PCS   2 PCS']].each { title, both ->
            assert read([HEAD + [COLUMNS + [(-300): title], row(1, 'Soap', both, '20.00', '200.00')]]).with { lines(it) == ['10 PCS 20 0 200'] && it.lines[0].rawName == 'Soap' && it.warnings[0].startsWith('Free goods (2)') }: both
        }
        def left = [60: 'Description', 200: 'HSN', 280: 'Qty', (-380): 'Rate', (-520): 'Amount'] as Map<Integer, String>
        ['1,000 PCS + 20 PCS', '1,000 + 20 PCS', '1,000 PCS+20'].each { both -> [[left, 280], [COLUMNS, -300]].each { heading, x ->
            assert read([HEAD + [heading as Map<Integer, String>, [60: 'Soap', 200: '3401', (x): both, (-380): '20.00', (-520): '20,000.00']]]).with { lines(it) == ['1000 PCS 20 0 20000'] && it.lines[0].rawName == 'Soap' && it.warnings[0].startsWith('Free goods (20)') }: "${both} at ${x}"
        } }
        // A number that begins the name of the first product is no serial number.
        assert read([HEAD + [[60: 'Description', (-300): 'Qty', (-380): 'Rate', (-520): 'Amount'] as Map<Integer, String>, [60: '7 Up', (-300): '10 PCS', (-380): '20.00', (-520): '200.00'], [60: 'Maaza', (-300): '5 PCS', (-380): '20.00', (-520): '100.00']]]).with { lines(it) == ['10 PCS 20 0 200', '5 PCS 20 0 100'] && it.lines*.rawName == ['7 Up', 'Maaza'] }
        // A pack a space in front of the quantity does not give it its unit, and stays where it is.
        ['10 PCS + 2', '10 PCS+2', '10PCS + 2PCS'].each { both -> ['1 KG', '500 GM', 'TIN'].each { pack ->
            assert read([HEAD + [[60: 'Description', (-226): 'Pack', 230: 'Qty', (-380): 'Rate', (-520): 'Amount'] as Map<Integer, String>, [60: 'Soap', (-226): pack, 230: both, (-380): '20.00', (-520): '200.00']]]).with { lines(it) == ['10 PCS 20 0 200'] && it.lines[0].rawName == 'Soap' && it.warnings[0].startsWith('Free goods (2)') }: "${pack} ${both}"
        } }
        assert read([HEAD + [[60: 'Description', 200: 'Qty', (-380): 'Rate', (-520): 'Amount'] as Map<Integer, String>, [60: 'Fortune Soya Refined Oil Special Tin', 200: '10 PCS + 2', (-380): '20.00', (-520): '200.00']]]).with { lines(it) == ['10 PCS 20 0 200'] && it.lines[0].rawName == 'Fortune Soya Refined Oil Special Tin' }
        assert read([HEAD + [[30: 'Qty', 100: 'Description', (-380): 'Rate', (-520): 'Amount'] as Map<Integer, String>, [30: '10 PCS+2', 100: 'Soap', (-380): '20.00', (-520): '200.00']]]).with { lines(it) == ['10 PCS 20 0 200'] && it.lines[0].rawName == 'Soap' && it.warnings[0].startsWith('Free goods (2)') }
        assert read([HEAD + [COLUMNS, [60: 'Maggi', 130: '1+1', 200: '1902', (-300): '10', (-380): '20.00', (-520): '200.00']]]).with { lines(it) == ['10 null 20 0 200'] && it.lines[0].rawName == 'Maggi 1+1' && !it.warnings }
        assert lines(read([HEAD + [COLUMNS, row(1, 'Soap', '10/2', '20.00', '200.00')]])) != ['10 null 20 0 200'], 'without the heading nobody knows what 10/2 is'
        [190, 210, 230].each { x -> ['500 GM', 'Tin'].each { size -> assert lines(read([HEAD + [wide, [60: 'Soap', (-330): '10', (-400): '20.00', (-520): '200.00'], [60: 'Batch A1', (x): size]]])) == ['10 null 20 0 200']: "${size} at ${x}" } }
        ['Cartons', 'Packets', 'Kilograms'].each { unit -> assert lines(read([HEAD + [wide, [60: 'Soap', (-330): '10', (-400): '20.00', (-520): '200.00'], [60: 'in paper', (-330): unit]]])) == ["10 ${com.trading.app.util.UnitOfMeasure.of(unit)} 20 0 200" as String]: unit }
        def noCodes = COLUMNS.findAll { it.key != 200 } as Map<Integer, String>, next = { int n, String name, String amount -> row(n, name, '10', '20.00', amount).findAll { it.key != 200 } as Map<Integer, String> }
        assert lines(read([HEAD + [noCodes, next(1, 'Tea', '200.00')], [next(2, 'Soap', '150.00'), next(3, 'Salt', '200.00')]])) == ['10 null 20 0 200', '10 null 20 0 150 ?', '10 null 20 0 200'], 'a doubtful line on page 2 that goes on with the numbers'
        def paid = read([HEAD + [COLUMNS, row(1, 'Sugar', '10 KG', '50.00', '500.00'), [60: 'Total', (-520): '500.00'], row(2, 'Cheque 445566', '1', '200.00', '200.00', [200: '4455']), row(2, 'Token amount', '1', '100.00', '100.00', [200: ''])]])
        assert lines(paid) == ['10 KG 50 0 500'] && paid.warnings.any { it.startsWith('Stands below the total, not taken as a product: 2 Cheque') } && paid.warnings.any { it.contains('2 Token amount') }
        assert lines(read([HEAD + [COLUMNS + [(-250): 'Cases'], row(1, 'Soap', '120', '20.00', '2,400.00', [(-250): '5'])]])) == ['120 null 20 0 2400'], 'cases beside the quantity are no question'
        def plain = COLUMNS.findAll { it.key != 30 }, other = { String name -> row(1, name, '10 KG', '60.00', '600.00').findAll { it.key != 30 } }
        def two = read([HEAD + [plain, other('Rice'), [60: 'Total', (-520): '600.00']], [[330: 'Invoice No. KM/78'], plain, other('Sugar'), [60: 'Total', (-520): '600.00']]])
        assert two.lines*.rawName == ['Rice'] && two.warnings.any { it.contains('Page 2') }
        assert read([HEAD + [COLUMNS + [(-340): 'Free'], row(1, 'Soap', '10 PCS', '20.00', '200.00', [(-340): '2'])]]).warnings.any { it.startsWith('Free goods (2)') }
        assert read([HEAD + [COLUMNS, row(1, 'Green Tea', '10 KG', '60.00', '600.00', [200: '9024020'])]]).lines[0].hsn == '09024020'
    }

    @Test
    void numberAndDateOfTheBill() {
        def head = { Map<Integer, String>... rows -> def bill = read([(rows as List) + [[30: 'Krishna Mills'], [30: 'GSTIN: 27AAPFU0939F1ZV'], [30: 'GSTIN: 09AAAAA0000A1Z0'], [:], COLUMNS, row(1, 'Sugar', '10 KG', '50.00', '500.00')]]); [bill.invoiceNumber, bill.invoiceDate?.toString()] }
        assert head([330: 'Invoice No.', 450: 'Mode/Terms 30 Days'], [330: 'KM/77', 450: 'Cash']) == ['KM/77', null]
        ['12/26-27', '26-27/0045', 'KM-45', '0045', 'INV/01/27'].each { assert head([330: "Invoice No: ${it}" as String], [330: 'Dated 1-Jan-27']) == [it, '2027-01-01'] }
        assert head([330: 'Invoice No: KM / 77'], [330: 'Date of Supply: 05-01-2027'], [330: 'Date: 01-01-2027']) == ['KM/77', '2027-01-01']
        assert head([330: 'Invoice No / Date : 12 / 01-01-2027']) == ['12', '2027-01-01']
        ['01.01.2027', '1st Jan 2027', 'Jan 1, 2027', '1-JAN-27', '01/January/2027', '2027-01-01'].each { assert head([330: 'Invoice No: 12'], [330: "Invoice Date: ${it}" as String], [330: 'Due Date: 31-01-2027'], [330: 'PO Date: 20-12-2026']) == ['12', '2027-01-01']: it }
        assert head([330: 'Invoice No: 12'], [330: 'Invoice Date: Friday'], [330: 'Due Date: 31-01-2027']) == ['12', null]
        ['Due Date: 31-Jan-27', 'Date & Time of Supply: 05-01-2027', 'Order Date 05-01-2027'].each { assert head([330: 'Invoice No: 12'], [330: it]) == ['12', null] }
    }

    @Test
    void anotherBillInTheSameFileIsTold() {
        def table = { String name, String amount -> [[30: 'S.N.', 60: 'Description of Goods', 240: 'HSN Code', (-350): 'Qty', (-450): 'Rate', (-570): 'Amount'], [30: '1', 60: name, 240: '1006', (-350): '10', (-450): '60.00', (-570): amount], [400: 'Grand Total', (-570): amount]] as List<Map<Integer, String>> }
        def bill = read([HEAD + table('Basmati Rice', '600.00'), HEAD + table('Brown Rice', '600.00')])
        assert bill.lines*.rawName == ['Basmati Rice'] && bill.warnings.any { it.contains('Page 2') && it.contains('Brown Rice') }
    }
}
