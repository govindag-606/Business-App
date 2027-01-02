package com.trading.app.service

import com.trading.app.service.BillRows.Row
import com.trading.app.service.BillRows.Word
import com.trading.app.util.UnitOfMeasure

import java.util.regex.Pattern

/** The heading of the goods table of a bill: which column holds what, whatever the order and the wording. */
class BillTable {

    enum Role { SERIAL, CODE, NAME, HSN, QTY, OTHER_QTY, FREE, UNIT, RATE, RATE_WITH_GST, MRP, PER, DISCOUNT, GST, GST_AMOUNT, TAXABLE, AMOUNT, TOTAL, OTHER }

    // First match wins, so the closer wording stands first. Hindi (Devanagari) headings are added as extra
    // alternatives so an all-Hindi goods table is read too; they never alter how an English heading matches.
    private static final Map<Pattern, Role> ROLES = [
        (~/(?i)\bhsn|\bsac\b|एचएसएन|एच\W*एस\W*एन|एसएसी/)                                                 : Role.HSN,
        (~/(?i)\b(?:description|particulars?)\b|विवरण|वस्तु|सामान|सेवा/)                                       : Role.NAME,
        (~/(?i)\bmrp\b|m\.r\.p|एमआरपी/)                                                                 : Role.MRP,
        (~/(?i)\b(?:item|material|product|part|batch|lot|sku|bar)\W*(?:code|no|number)\b|\b(?:batch|lot|exp|mfg|expiry)\b/): Role.CODE,
        (~/(?i)^\W*(?:s|sr|sl|si|serial)\b\W*(?:no|n|number)?\W*$|^\W*(?:no\W*|#|s\W?no\W*)$|क्रम|क्रमांक/)      : Role.SERIAL,
        (~/(?i)\btaxable|assessable|करयोग्य|कर\s*योग्य/)                                                   : Role.TAXABLE,
        (~/(?i)\b(?:qty|quantity|billed)\b\W*(?:[+&\/(]|incl\w*)\W*(?:incl\w*\W*)?(?:free|sch(?:eme)?)\b(?!\W*dis)/) : Role.QTY,
        (~/(?i)\bdis(?:c(?:ount)?)?\b|\bsch(?:eme)?\b|\bless\b|\bc\.?d\b|छूट|बट्टा/)                           : Role.DISCOUNT,
        (~/(?i)\b(?:rate|price)\b.*\b(?:incl|with\s+(?:tax|gst))/)                                       : Role.RATE_WITH_GST,
        (~/(?i)\b(?:[csiu]t?gst|gst|tax|cess|central|state|integrated)\b.*\b(?:amt|amount|rs|value)\b/)     : Role.GST_AMOUNT,
        (~/(?i)\b(?:[csiu]t?gst|gst|tax|cess)\b|जीएसटी|सीजीएसटी|एसजीएसटी|आईजीएसटी|कर/)                      : Role.GST,
        (~/(?i)^\W*free\b|\bfree\W*$/)                                                                 : Role.FREE,
        (~/(?i)\b(?:bags?|pack(?:s|ing|ages?)?|pkgs?|box(?:es)?|alt|gross|shipped|actual|cases?|tare)\b.*\b(?:qty|quantity|wt|weight|nos?)\b|^\W*(?:nos?\W*(?:of\W*)?)?(?:bags?|pkgs?|packages|boxes|cases|cartons?|drums?|tins?)\W*$/): Role.OTHER_QTY,
        (~/(?i)\b(?:rate|price)\b|दर|भाव/)                                                               : Role.RATE,
        (~/(?i)\b(?:qty|quantity|weight|wt|wgt|qnty)\b|मात्रा/)                                               : Role.QTY,
        (~/(?i)^\W*per\W*$/)                                                                            : Role.PER,
        (~/(?i)^\W*(?:units?|uom|uqc)\W*$|इकाई|यूनिट/)                                                    : Role.UNIT,
        (~/(?i)\btotal\b|\bnet\s*(?:amt|amount|value)\b|कुल/)                                              : Role.TOTAL,
        (~/(?i)\b(?:amt|amount|value)\b|राशि|रकम|मूल्य|कीमत/)                                                : Role.AMOUNT,
        (~/(?i)\b(?:desc|goods|items?|products?|commodity|material|name|details)\b|माल|नाम/): Role.NAME
    ]
    private static final Set<String> WORDS = ("s sr sl si serial no nos number item items description desc particular particulars product products goods service services commodity material " +
        "code hsn sac batch lot qty qnty quantity weight wt wgt net nett gross billed shipped actual free bag bags pcs pkg pkgs packages pack packing box boxes case cases alt unit units uom uqc rate price " +
        "per mrp disc discount dis cd sch scheme less taxable assessable value amount amt total tax gst cgst sgst igst utgst cess central state integrated rs inr in of and the incl inclusive excl " +
        "exclusive before after with without kg kgs mt qtl ltr name details exp mfg expiry basic tare size grade brand type m r p c d").split(" ") as Set
    // Hindi (Devanagari) heading words, so a goods table headed in Hindi is recognised as a heading.
    private static final Set<String> HINDI = ("क्रम क्रमांक क्र संख्या सं विवरण माल वस्तु वस्तुओं सामान नाम सेवा सेवाओं मात्रा इकाई यूनिट दर भाव मूल्य राशि रकम कीमत कुल योग योग्य करयोग्य कर " +
        "छूट बट्टा एचएसएन एसएसी एच एस एन जीएसटी सीजीएसटी एसजीएसटी आईजीएसटी एमआरपी मद का के की व एवं और").split(" ") as Set
    private static final Pattern JOINED = ~/(?i)^(?:taxable|assessable|total|net|tax|[csiu]?gst|disc\w*|unit|basic|bag|item|material|hsn|product|sl|sr|s|bill(?:ed)?|description|name|of)\W* (?:value|amount|amt|rate|price|no|code|name|qty|of|goods|services?)\W*$|^\S+ (?:[(%&\/]\S*|of|goods)$/

    static class Column { Role role; Word at }

    List<Column> columns = []
    int firstRow              // the row below the heading

    /** The same columns on a page that does not repeat the heading. */
    BillTable goingOn() { new BillTable(columns: columns) }

    boolean has(Role... roles) { columns.any { it.role in (roles as List) } }
    Column column(Role role) { columns.find { it.role == role } }

    /** The first goods table at or below this row; null when its heading is not recognised. */
    static BillTable find(List<Row> rows, int from = 0) {
        for (int i = from; i < rows.size(); i++) {
            if (!headingWords(rows[i])) continue
            BillTable best = null
            // A heading may take several rows, and a row of something else may stand right above it.
            for (int start = i; start < rows.size() && start < i + 5 && headingWords(rows[start]); start++) {
                int end = start
                while (end + 1 < rows.size() && headingWords(rows[end + 1]) && rows[end + 1].y - rows[start].y <= 26.0f) end++
                def table = new BillTable(columns: columnsOf(rows[start..end]), firstRow: end + 1)
                if (table.isOfGoods() && (best == null || table.known() >= best.known())) best = table
            }
            if (best != null) return best
        }
        return null
    }

    /** A table of the tax per HSN code, below the goods: its rows are not goods. */
    static boolean isTaxSummary(Row row) { headingWords(row) && row.text =~ /(?i)hsn|sac/ && row.text =~ /(?i)taxable|cgst|sgst|igst|central|tax/ && !(row.text =~ /(?i)qty|quantity|\brate\b.*\bper\b/) }

    private boolean isOfGoods() {
        has(Role.QTY, Role.OTHER_QTY) && has(Role.RATE, Role.RATE_WITH_GST, Role.TAXABLE, Role.AMOUNT, Role.TOTAL) && has(Role.NAME, Role.HSN) && known() >= 4
    }
    private int known() { columns.findAll { it.role != Role.OTHER }*.role.toSet().size() }

    private static boolean headingWords(Row row) {
        if (row.words.any { it.text =~ /\d{3}|\d\.\d/ }) return false
        def parts = row.words.collect { it.text.toLowerCase().split(/[^a-z\p{InDevanagari}]+/).findAll() }.findAll()
        return parts && parts.count { all -> all.every { it in WORDS || it in HINDI } } * 2 >= parts.size()
    }

    private static List<Column> columnsOf(List<Row> heading) {
        List<List<List>> cells = []      // each: its words with the number of their row
        heading.eachWithIndex { row, int r ->
            List<List<Word>> parts = []
            row.words.eachWithIndex { w, i ->
                def before = i ? row.words[i - 1] : null
                float gap = before ? w.x1 - before.x2 : 0.0f
                boolean same = before && (gap <= 0.45f * w.size || (gap <= 1.0f * w.size && JOINED.matcher("${before.text} ${w.text}").find()))
                if (same) parts[-1] << w else parts << [w]
            }
            parts.each { part ->
                def touching = cells.findAll { cell -> cell.any { it[1].overlaps(new Word(x1: part[0].x1, x2: part[-1].x2)) } }
                def cell = touching ? touching.sum() as List : []
                cells.removeAll(touching)
                cell.addAll(part.collect { [r, it] })
                cells << cell
            }
        }
        return cells.collect { cell ->
            def words = cell.toSorted { a, b -> a[0] <=> b[0] ?: Float.compare(a[1].x1, b[1].x1) }.collect { it[1] as Word }
            String title = words*.text.join(" ")
            new Column(role: ROLES.find { it.key.matcher(title).find() }?.value ?: Role.OTHER, at: new Word(text: title, x1: words*.x1.min(), x2: words*.x2.max()))
        }.toSorted { a, b -> Float.compare(a.at.x1, b.at.x1) }
    }

    /** The column a figure stands in: the one above it, else the nearest. */
    Column columnOf(Word w) { columns.min { c -> float shared = Math.min(w.x2, c.at.x2) - Math.max(w.x1, c.at.x1); -shared } }
    Role roleOf(Word w) { columnOf(w).role }

    /** KG for a figure below "Wgt (kg)", BAG below "No of Bags". */
    String headingUnit(Word w) { columnOf(w).at.text.split(/[^A-Za-z]+/).findAll { !(it ==~ /(?i)no|units?/) }.findResult { UnitOfMeasure.of(it) } }

    /** The name may be wider than its heading: it goes up to the next column. */
    boolean inName(Word w) {
        int i = columns.findIndexOf { it.role == Role.NAME }
        if (i < 0) return false
        float left = i > 0 ? columns[i - 1].at.x2 : -1.0f, right = i + 1 < columns.size() ? columns[i + 1].at.x1 : Float.MAX_VALUE
        return w.middle > left && w.middle < right
    }

    /** False when the rate stands before the quantity. */
    boolean isQtyFirst() {
        def qty = column(Role.QTY) ?: column(Role.OTHER_QTY), rate = column(Role.RATE) ?: column(Role.RATE_WITH_GST)
        return qty == null || rate == null || qty.at.x1 < rate.at.x1
    }
}
