package com.trading.app.service

import com.trading.app.dto.BillDraftDTO.LineDraft
import org.junit.jupiter.api.Test

/** A goods table headed in Hindi (Devanagari) is recognised and its lines read. All names/figures are made up. */
class BillTableHindiTest {

    /** Build one text line with each value starting at its character column (figures align under their heading). */
    private static String line(Map<Integer, String> cols) {
        StringBuilder s = new StringBuilder()
        cols.sort().each { int col, String text -> while (s.length() < col) s.append(' ' as char); s.append(text) }
        return s.toString()
    }

    // क्रम=serial, विवरण=description, एचएसएन=HSN, मात्रा=quantity, दर=rate, राशि=amount
    private static final String HEADING = line([0: 'क्रम', 8: 'विवरण', 28: 'एचएसएन', 40: 'मात्रा', 50: 'दर', 58: 'राशि'])

    @Test
    void hindiHeadingIsRecognisedWithTheRightColumns() {
        def table = BillTable.find(BillRows.ofText([HEADING]))
        assert table != null: 'a Hindi goods heading must be recognised'
        def roles = table.columns*.role
        [BillTable.Role.SERIAL, BillTable.Role.NAME, BillTable.Role.HSN,
         BillTable.Role.QTY, BillTable.Role.RATE, BillTable.Role.AMOUNT].each {
            assert it in roles: "role ${it} missing from ${roles}"
        }
    }

    @Test
    void goodsUnderAHindiHeadingAreRead() {
        String data = line([0: '1', 8: 'चावल', 28: '1006', 40: '12', 50: '60', 58: '720'])
        List<LineDraft> lines = BillLineItems.extractLineItems([HEADING, data])
        assert lines.size() == 1: "lines: ${lines*.rawName}"
        LineDraft l = lines[0]
        assert l.rawName == 'चावल': l.rawName
        assert l.hsn == '1006': l.hsn
        assert (l.quantity as BigDecimal).compareTo(12.0G) == 0: l.quantity
        assert (l.rate as BigDecimal).compareTo(60.0G) == 0: l.rate
        assert (l.taxable as BigDecimal).compareTo(720.0G) == 0: l.taxable
    }

    @Test
    void englishHeadingStillReadsTheSameWay() {
        // guards that the Devanagari additions did not change English detection
        String heading = line([0: 'Sl', 8: 'Description', 28: 'HSN', 40: 'Qty', 50: 'Rate', 58: 'Amount'])
        String data = line([0: '1', 8: 'Sugar', 28: '1701', 40: '12', 50: '60', 58: '720'])
        List<LineDraft> lines = BillLineItems.extractLineItems([heading, data])
        assert lines.size() == 1 && lines[0].rawName == 'Sugar' && lines[0].hsn == '1701'
    }
}
