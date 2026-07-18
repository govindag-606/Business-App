package com.trading.app.service

import com.trading.app.entity.ledger.TransactionType
import org.junit.jupiter.api.Test

import java.time.LocalDate
import static org.junit.jupiter.api.Assertions.*

/**
 * Real-bill fixture test — validates end-to-end parsing against text extracted
 * by PDFBox from a genuine Indian GST invoice (Zoho-style layout, B2C, single line).
 *
 * The fixture lives at test/resources/bill-samples/invoice-b2c-single-line.txt.
 * Iterate the parser against these expectations until every assertion passes.
 */
class BillTextParserTest {

    private static final String FIRM_GSTIN = "09AAAAA0000A1Z0"

    private String loadFixture(String name) {
        def stream = this.class.getResourceAsStream("/bill-samples/${name}")
        if (!stream) throw new IllegalStateException("Fixture not found: ${name}")
        return stream.text
    }

    // ─── B2C bill: only firm's GSTIN, customer is unregistered ────────────

    @Test
    void b2cBill_directionIsSale() {
        def text = loadFixture("invoice-b2c-single-line.txt")
        def draft = BillTextParser.parse(text, FIRM_GSTIN)
        assertEquals(TransactionType.SALE, draft.direction, "B2C bill (only firm GSTIN) → SALE")
    }

    @Test
    void b2cBill_partyGstinIsNull() {
        def text = loadFixture("invoice-b2c-single-line.txt")
        def draft = BillTextParser.parse(text, FIRM_GSTIN)
        assertNull(draft.partyGstin, "B2C party has no GSTIN")
    }

    @Test
    void b2cBill_partyNameExtracted() {
        def text = loadFixture("invoice-b2c-single-line.txt")
        def draft = BillTextParser.parse(text, FIRM_GSTIN)
        assertEquals("Ramesh Kumar", draft.partyName, "Party name from 'Customer Details:' label")
    }

    @Test
    void b2cBill_invoiceNumberExtracted() {
        def text = loadFixture("invoice-b2c-single-line.txt")
        def draft = BillTextParser.parse(text, FIRM_GSTIN)
        assertEquals("2026-27/126", draft.invoiceNumber, "Invoice number from label")
    }

    @Test
    void b2cBill_invoiceDateExtracted() {
        def text = loadFixture("invoice-b2c-single-line.txt")
        def draft = BillTextParser.parse(text, FIRM_GSTIN)
        assertEquals(LocalDate.of(2026, 7, 5), draft.invoiceDate, "05 Jul 2026 parsed")
    }

    @Test
    void b2cBill_grandTotalExtracted() {
        def text = loadFixture("invoice-b2c-single-line.txt")
        def draft = BillTextParser.parse(text, FIRM_GSTIN)
        assertEquals(new BigDecimal("17700.00"), draft.billTotal, "Amount Payable = 17,700.00")
    }

    @Test
    void b2cBill_singleLineItem() {
        def text = loadFixture("invoice-b2c-single-line.txt")
        def draft = BillTextParser.parse(text, FIRM_GSTIN)
        assertEquals(1, draft.lines.size(), "Should extract exactly 1 line item")
    }

    @Test
    void b2cBill_lineItemFields() {
        def text = loadFixture("invoice-b2c-single-line.txt")
        def draft = BillTextParser.parse(text, FIRM_GSTIN)
        assertEquals(1, draft.lines.size())
        def line = draft.lines[0]
        assertEquals("73102110", line.hsn, "HSN")
        assertEquals(new BigDecimal("500"), line.quantity, "Qty from '500 TIN' unit token")
        assertEquals(new BigDecimal("30.00"), line.rate, "Rate per unit")
        assertEquals(new BigDecimal("17700.00"), line.amount, "Line total")
        assertEquals(new BigDecimal("18"), line.gstRate, "GST rate from '(18%)' on the line")
        assertEquals("Old Tin Container", line.rawName, "Product name (row 1, before HSN) — NOT merged with description row")
        assertEquals("Old tin", line.description, "Description (row 2, continuation) kept separate")
    }

    // ─── Regex sanity (kept from v1 for continuity) ──────────────────────────

    @Test
    void gstinPatternMatchesRealBill() {
        def text = loadFixture("invoice-b2c-single-line.txt")
        def gstins = BillTextParser.findAllGstins(text)
        assertEquals(1, gstins.size(), "Only firm GSTIN on B2C bill")
        assertEquals("09AAAAA0000A1Z0", gstins[0])
    }

    @Test
    void rejectsBillWithoutFirmGstin() {
        def text = loadFixture("invoice-b2c-single-line.txt")
        def other = "27AAAAA0000A1Z5"  // wrong firm GSTIN
        def ex = assertThrows(IllegalArgumentException) {
            BillTextParser.parse(text, other)
        }
        assertTrue(ex.message.contains("not found"), "Should reject if firm GSTIN missing from bill")
    }

    // ─── Firm name extraction & fuzzy matching ────────────────────────────────

    @Test
    void extractsFirmNameFromBill() {
        def text = loadFixture("invoice-b2c-single-line.txt")
        def draft = BillTextParser.parse(text, FIRM_GSTIN)
        assertNotNull(draft.firmNameExtracted, "Firm name should be extracted from bill")
    }

    @Test
    void fuzzyMatchesFirmNameWithExactMatch() {
        assertTrue(BillTextParser.fuzzyNameMatch("Bankey Bihari", "Bankey Bihari"))
    }

    @Test
    void fuzzyMatchesFirmNameWithShreeShriVariant() {
        assertTrue(BillTextParser.fuzzyNameMatch("Shree Bankey Bihari", "Shri Bankey Bihari"))
    }

    @Test
    void fuzzyMatchesFirmNameWithPvtLtdVariant() {
        assertTrue(BillTextParser.fuzzyNameMatch("Shree Bankey Bihari Private Limited", "Shri Bankey Bihari Pvt Ltd"))
    }

    @Test
    void fuzzyMatchesFirmNameWithMinorSpellingVariant() {
        assertTrue(BillTextParser.fuzzyNameMatch("Bankey Bahari", "Bankey Bihari"), "1-char difference should match")
    }

    @Test
    void rejectsFirmNameWithMajorMismatch() {
        assertFalse(BillTextParser.fuzzyNameMatch("Different Company Ltd", "Bankey Bihari Pvt Ltd"))
    }
}
