package com.trading.app.service

import com.trading.app.util.BillNameMatcher
import org.junit.jupiter.api.Test
import java.util.regex.Pattern

import static org.junit.jupiter.api.Assertions.assertEquals
import static org.junit.jupiter.api.Assertions.assertTrue
import static org.junit.jupiter.api.Assertions.assertNotNull

/**
 * Narrow test for bill-parsing regexes — the fragile bit of BillImportService.
 * Doesn't spin Spring; asserts the patterns match against a synthetic invoice.
 * ponytail: guards the regexes only; end-to-end PDF flow is manual.
 */
class BillImportServiceTest {

    private static final Pattern GSTIN = ~/\b(\d{2}[A-Z]{5}\d{4}[A-Z][1-9A-Z]Z[0-9A-Z])\b/
    private static final Pattern INVOICE_NO = ~/(?i)(?:invoice|bill|inv)[\s.]*(?:no|number|#)[\s.:]*([A-Z0-9\/\-]+)/
    private static final Pattern GRAND_TOTAL = ~/(?i)(?:grand\s*total|total\s*amount|net\s*amount|invoice\s*total|amount\s*payable)[\s:.]*(?:₹|Rs\.?)?\s*([\d,]+\.\d{2})/

    // A synthetic invoice — firm sells to buyer, GST invoice format
    private static final String INVOICE_TEXT = '''
        BANKEY BIHARI TRADERS
        1/10, Sadar Bazar, Agra
        GSTIN: 09ABCDE1234F1Z5

        Invoice No: INV/2025-26/0042
        Date: 15/07/2025

        Bill To:
        ABC Wholesalers Pvt Ltd
        22 Market Road, Mumbai
        GSTIN: 27PQRST5678G1Z9

        Description       HSN     Qty    Rate    Amount
        Refined Palm Oil  1512    50.00  120.00  6,000.00
        Sunflower Oil     1512    20.00  150.00  3,000.00

        Grand Total: ₹ 9,000.00
    '''

    @Test
    void extractsBothGstins() {
        def gstins = [] as Set
        def m = GSTIN.matcher(INVOICE_TEXT)
        while (m.find()) gstins << m.group(1)
        assertEquals(2, gstins.size(), "should find seller + buyer GSTINs")
        assertTrue(gstins.contains("09ABCDE1234F1Z5"))
        assertTrue(gstins.contains("27PQRST5678G1Z9"))
    }

    @Test
    void detectsDirectionByPosition() {
        // Firm GSTIN appears BEFORE buyer GSTIN → firm is seller → SALE
        int firmPos = INVOICE_TEXT.indexOf("09ABCDE1234F1Z5")
        int buyerPos = INVOICE_TEXT.indexOf("27PQRST5678G1Z9")
        assertTrue(firmPos < buyerPos, "firm should appear first (seller position)")
    }

    @Test
    void extractsInvoiceNumber() {
        def m = INVOICE_NO.matcher(INVOICE_TEXT)
        assertTrue(m.find())
        assertEquals("INV/2025-26/0042", m.group(1))
    }

    @Test
    void extractsGrandTotal() {
        def m = GRAND_TOTAL.matcher(INVOICE_TEXT)
        assertTrue(m.find())
        assertEquals("9,000.00", m.group(1))
    }

    @Test
    void gstinRejectsInvalid() {
        assertTrue(!GSTIN.matcher("INVALIDNOTGSTIN").find())
        // 4 digits instead of 5 letters — should fail
        assertTrue(!GSTIN.matcher("09ABCD1234F1Z5").find())
    }

    @Test
    void ourProductIsTakenOnlyWhenItIsSurelyTheSame() {
        assert [['1507', '15079010'], ['150790', '15079010'], ['15071000', '15079010'], [null, '1507'], ['1507', '1514']].collect { BillNameMatcher.sameHsn(it[0], it[1]) } == [true, true, null, null, false]
        [['Soya Refined', 'Soya Refined Oil', true], ['R.B.D. Palmolein', 'RBD Palmolein', null], ['Ref. Soya Oil', 'Soya Refined Oil', null], ['Soya Refined Oil', 'Soya Refined', true], ['Palm Oil', 'PALM OIL', false]].each { assert BillNameMatcher.sameProduct(it[0], it[1], it[2]): it }
        [['Soya Refined Oil', 'Soya Refined', null], ['Rice Bran Oil', 'Rice', false], ['Mustard Oil Cake', 'Mustard Oil', false], ['Soya Refined', 'Soya Refined Oil', false], ['Mustard Oil', 'Mustard Oil Cake', null], ['Brown Rice', 'Crown Rice', true], ['Mustard Oil 5 Ltr', 'Mustard Oil 1 Ltr', true], ['Brown Rice', 'Basmati Rice', true]]
            .each { assert !BillNameMatcher.sameProduct(it[0], it[1], it[2]): it }
    }
}
