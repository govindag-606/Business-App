package com.trading.app.service

import com.trading.app.dto.BillDraftDTO.LineDraft
import com.trading.app.service.BillRows.Row
import com.trading.app.service.BillRows.Word
import com.trading.app.service.BillTable.Role
import com.trading.app.util.UnitOfMeasure

import java.util.regex.Pattern

/** The product rows of a bill, for {@link BillTextParser}. The heading tells the columns, the arithmetic (quantity x rate = amount) decides. */
class BillLineItems {

    // Amount: allow with or without ₹, Indian comma grouping, always ends in .dd
    private static final Pattern AMOUNT =
        ~/(?:₹|Rs\.?)?\s*([\d]{1,3}(?:,\d{2,3})*\.\d{2}|\d+\.\d{2})/
    private static final Pattern FIGURE = ~/(?i)^[^\p{Alnum}\-]{0,3}(?:rs\.?)?[^\p{Alnum}\-]?(\d{1,3}(?:,\d{2,3})+|\d+)(\.\d+)?(?:(%)|[^\p{Alnum}%]?(%?))[^\p{Alnum}]?([A-Za-z]{0,10})\.?\)?$/
    private static final Pattern WITH_FREE = ~/(?i)^(\d+(?:\.\d+)?)\+(\d+(?:\.\d+)?)(?:f|free)?$/        // "10+2": 2 are free
    private static final Pattern BOTH = ~/(?i)^(\d{1,3}(?:,\d{2,3})+(?:\.\d+)?|\d+(?:\.\d+)?)\s*([+\/(]|\s)\s*(\d{1,3}(?:,\d{2,3})+(?:\.\d+)?|\d+(?:\.\d+)?)\s*\)?\s*(?:f|free)?$/
    private static final Pattern HSN = ~/^(\d{4}|\d{6}|\d{8})$/
    private static final Pattern HSN_BELOW = ~/(?i)\b(?:hsn|sac)\b[^\d]{0,12}(\d{4}|\d{6}|\d{8})\b/

    // Rows about money, not goods. They look like a product row when a cheque, UPI or receipt number has the length of an HSN code.
    private static final Pattern PAYMENT_ROW =
        ~/(?i)\b(paid|payments?|received|recd|refund(?:ed)?|upi|neft|rtgs|imps|utr|phone\s*pe|g\s*pay|google\s*pay|paytm|emi|sub[\s\-]*total|grand\s*total|round(?:ed|ing)?[\s\-]*off|(?:carried|brought)\s*(?:forward|over)|[bc]\/f|a\/c)(?![A-Za-z])/
    // Also the start of some product names (Cash Box, Receipt Book, Total engine oil): then the figures decide.
    private static final Pattern TOTAL_ROW =
        ~/(?i)^\W*(?:(?:less|add|net|old|prev(?:ious)?|last|opening|closing|by|to|against|amount|amt)\b[\s:.\-]*)*(?:total|advance|balance|bal|dues?|outstanding|cash|cheque|chq|receipt|bank|card|bill|invoice|challan|order|ref(?:erence)?|payable|amount|amt|hsn|sac|tax|taxable|(?:output|input)?\s*[csi]?gst|cess|less|discount|freight|cartage|packing|loading|insurance|tcs)\b/
    private static final Pattern TOTAL_ONLY = ~/(?i)^\W*(?:(?:net|gross|page|bill|invoice)\s+)?total\b\W*(?:qty|quantity|amount|value|tax|items?)?\W*$/
    // Below the first one only a line that goes on with the goods counts, below the second one nothing.
    private static final Pattern PLAIN_TOTAL = ~/(?i)^\W*(?:(?:net|gross|sub|page)[\s\-]*)?total\b[^A-Za-z]*(?:(?:rs|inr|qty|kgs?|nos|pcs|amount|value)\b[^A-Za-z]*)*$/
    private static final Pattern GRAND_TOTAL = ~/(?i)\b(?:grand\s*total|(?:net|total|amount)\s*(?:amount\s*)?payable|amount\s*chargeable|(?:invoice|bill)\s*(?:total|value|amount)|net\s*amount|total\s*(?:invoice\s*)?(?:amount|value))\b/
    private static final Pattern SERIAL = ~/^\(?(\d{1,3})[.)]?$/
    private static final Pattern TAX_OF_BILL = ~/(?i)\b([csi]|ut)gst\b[^%\d]{0,12}(\d{1,2}(?:\.\d+)?)\s*%/

    private static final List<BigDecimal> HALF_RATES = [1.5G, 2.5G, 6.0G, 9.0G, 14.0G, 20.0G]     // CGST or SGST alone
    private static final List<BigDecimal> FULL_RATES = [0.25G, 1.0G, 1.5G, 3.0G, 5.0G, 6.0G, 7.5G, 12.0G, 18.0G, 28.0G, 40.0G]

    /** One number of a row. */
    private static class Figure { BigDecimal value; boolean percent, money; String unit; Role role; Word word }
    /** What a row comes to: quantity x rate / each - discount = taxable. Unclear: with quantity and rate the other way round it fits as well. */
    private static class Sum { Figure quantity, rate; List<Figure> less; BigDecimal each, discount = 0.0G, taxable; int points; boolean unclear, hadGst }
    private static final List<Role> NOT_QTY = [Role.FREE, Role.DISCOUNT, Role.GST, Role.GST_AMOUNT, Role.MRP, Role.TAXABLE, Role.AMOUNT, Role.TOTAL]
    private static final List<Role> NOT_RATE = [Role.FREE, Role.QTY, Role.OTHER_QTY, Role.DISCOUNT, Role.GST, Role.GST_AMOUNT, Role.MRP]
    private static final List<Role> NOT_AMOUNT = [Role.FREE, Role.QTY, Role.OTHER_QTY, Role.RATE, Role.RATE_WITH_GST, Role.DISCOUNT, Role.GST, Role.MRP]

    static List<LineDraft> extractLineItems(List<String> lines, List<String> notes = []) {
        List<Row> rows = BillRows.ofText(lines)
        return withRates(read(rows, notes), rows)
    }

    /** Lines without a GST rate of their own get the one from the tax rows of the bill. */
    static List<LineDraft> withRates(List<LineDraft> lines, List<Row> rows) {
        lines.findAll { it.gstRate == null && it.taxable != null }.each { it.gstRate = rateElsewhere(it, rows) }
        return lines
    }

    /** @param notes gets a word on every row that looks like a product and was not taken */
    static List<LineDraft> read(List<Row> rows, List<String> notes, BillTable heading = BillTable.find(rows)) {
        def read = { BillTable table -> List<String> told = []; [lines: linesOf(rows, table, told), notes: told] }
        def best = read(heading)
        // The heading may stand elsewhere than its figures; then the order of the words alone tells more.
        if (heading != null && !best.lines.any { it.workedOut }) best = [best, read(null)].max { one -> 100 * one.lines.count { it.workedOut } + one.lines.count { it.hsn } }
        notes.addAll(best.notes as List<String>)
        return best.lines as List<LineDraft>
    }

    private static List<LineDraft> linesOf(List<Row> rows, BillTable table, List<String> notes) {
        def note = { String why, Row row -> String n = "${why}: ${row.text.trim().replaceAll(/\s+/, ' ').take(90)}"; if (!(n in notes)) notes << n }
        List<LineDraft> out = []
        int below = 0             // 1 = below a total, 2 = below the grand total
        for (int i = table?.firstRow ?: 0; i < rows.size(); i++) {
            Row row = rows[i], next = i + 1 < rows.size() && rows[i + 1].y - row.y <= 20.0f ? rows[i + 1] : null
            if (table != null && BillTable.isTaxSummary(row)) break
            if (out && GRAND_TOTAL.matcher(row.text).find() && BillTable.find([row]) == null) below = 2
            else if (out && !below && PLAIN_TOTAL.matcher(row.text).matches()) below = 1
            List<Word> words = withFree(row.words, table)
            String serial = words.size() > 1 && SERIAL.matcher(words[0].text).matches() && (table == null || table.roleOf(words[0]) == Role.SERIAL || !table.has(Role.SERIAL) && !(table.roleOf(words[0]) in [Role.QTY, Role.OTHER_QTY])) ? words[0].text.replaceAll(/\D/, "") : null
            // "7 Up": without a column for it, a number that does not go on belongs to the name.
            boolean numbered = serial && table && !table.has(Role.SERIAL) && words[1].x1 - words[0].x2 <= words[0].size && (serial as int) != ((out && out[-1].serial ? out[-1].serial : '0') as int) + 1
            if (numbered) serial = null
            if (serial) words = words.drop(1)
            Word hsn = hsnOf(words, table)
            if (hsn == null && table == null) continue

            List<Word> name = withoutFigures(table?.has(Role.NAME) ? words.findAll { !it.is(hsn) && table.inName(it) } : words.takeWhile { !it.is(hsn) }, table)
            List<Figure> figures = figuresOf(words.findAll { w -> !w.is(hsn) && !name.any { it.is(w) } }, table)
            String title = name ? name*.text.join(" ").trim() : ""
            boolean named = title.replaceAll(/[^\p{L}]/, "").length() >= (table != null && (hsn != null || numbered) ? 2 : 3)
            if (!figures.any { !it.percent && (it.money || table != null) } || (!named && (serial == null || table == null))) continue

            unitsByHeading(figures, words, table)
            unitsBelow(figures, rows, i, table)
            Sum sum = workOut(figures, words, table)
            boolean counted = figures.any { it.unit }, aboutPayment = PAYMENT_ROW.matcher(row.text).find(), takenOff = serial == null && hsn == null && title =~ /(?i)^\W*less\b/
            boolean goods = !TOTAL_ONLY.matcher(title).matches() && !takenOff &&
                (sum != null && (counted || ((sum.quantity.value > 1.0G || hsn != null) && !aboutPayment)) || serial != null && counted && !aboutPayment)
            if (!goods && (aboutPayment || TOTAL_ROW.matcher(title).find())) {
                if (hsn != null || sum != null && !TOTAL_ONLY.matcher(title).matches()) note("Read as a payment or total, not as a product", row)
                continue
            }
            if (sum == null && hsn == null && serial == null && !(table != null && !below && counted && figures.size() > 2)) {
                if (table != null && !below && figures.count { !it.percent } > 1 && figures.any { it.money }) note("Could not be read as a product", row)
                continue
            }

            LineDraft line = lineOf(sum, figures, table)
            line.hsn = hsn?.text?.replace(".", "")?.with { it.length() % 2 ? "0" + it : it } ?: hsnBelow(next)      // a spreadsheet drops the first 0
            line.rawName = (named ? title : nameAround(rows, i, table)).take(255)
            line.description = named ? descriptionOf(next, table)?.take(255) : null
            line.unit = sum ? sum.quantity.unit ?: unitOfRate(sum.rate, words, table) : figures.find { it.unit }?.unit
            line.serial = serial
            if (sum?.unclear) line.ask = "The bill does not show which figure is the quantity and which is the rate."
            else if (sum != null && line.unit == null && figures.any { it.unit && it.role == Role.QTY }) line.ask = "The bill also has ${figures.find { it.unit && it.role == Role.QTY }.with { "${UnitOfMeasure.plain(it.value)} ${it.unit}" }}. Is ${UnitOfMeasure.plain(line.quantity)} in the unit of your stock?"
            else if (sum != null && !sum.less && figures.any { it.role == Role.DISCOUNT && it.value > 0.0G } && (sum.quantity.value * sum.rate.value / sum.each - sum.taxable).abs() > 0.05G) line.ask = "The bill has a discount, but the amount fits only roughly. Is the rate before or after the discount?"

            boolean goesOn = serial != null && out && out[-1].serial != null && (serial as int) == (out[-1].serial as int) + 1
            def same = out.find { it.hsn == line.hsn && it.rawName == line.rawName && it.quantity == line.quantity && it.amount == line.amount }
            if (below == 2 || below == 1 && !(sum != null && (goesOn && (hsn != null || out.any { !it.hsn }) || hsn != null && !same) && !TOTAL_ROW.matcher(title).find())) {
                if (!same && (sum != null || counted)) note("Stands below the total, not taken as a product", row)      // the same again is a second copy of the bill
                continue
            }
            if (same && same.serial == serial) note("Stands on the bill twice, both are below; untick one if it was bought once", row)
            def free = figures.find { it.value > 0.0G && it.role == Role.FREE }?.value ?: words.findResult { def m = WITH_FREE.matcher(it.text); m.matches() && table?.roleOf(it) == Role.QTY ? m.group(2) as BigDecimal : null }
            if (free) note("Free goods (${UnitOfMeasure.plain(free)}) are not in the quantity" as String, row)
            if (sum?.hadGst) note("The rate on the bill has GST in it, it is shown without GST", row)
            out << line
        }
        return out
    }

    /** "10 + 2" in the column of the quantity is one figure, like "10+2"; below "Qty / Free" also "10 / 2", "10 (2)" and "10   2". The unit may stand behind each. */
    private static List<Word> withFree(List<Word> words, BillTable table) {
        if (table == null) return words
        List<Word> out = words
        def counts = { Word w -> w.text.replaceAll(/[\d,.+\/()]+/, " ").trim().split(/\s+/).every { String s -> !s || s ==~ /(?i)f|free/ || UnitOfMeasure.of(s) } }
        def close = { Word left, Word right -> right.x1 - left.x2 <= right.size * 0.7f }
        words.findAll { table.roleOf(it) == Role.QTY }.groupBy { table.columnOf(it) }.each { column, all ->
            // "10 PCS + 2 PCS" is wider than a narrow column: what is only a space away on either side may belong to it.
            int first = words.findIndexOf { it.is(all[0]) }, last = words.findIndexOf { it.is(all[-1]) }, from = first, to = last
            while (from > 0 && close(words[from - 1], words[from]) && counts(words[from - 1])) from--
            while (to < words.size() - 1 && close(words[to], words[to + 1]) && counts(words[to + 1]) && (words[to + 1].text =~ /\d/ || !table.inName(words[to + 1]))) to++
            for (List<Word> part in (from..first).collectMany { int f -> (to..last).collect { int l -> words[f..l] } } + [all]) {
                // The unit stands behind the figure. In front of it, it is the one of a pack: "Tin 10 PCS + 2".
                List<Word> figures = part.findAll(counts).dropWhile { !(it.text =~ /\d/) }, own = figures.findAll { w -> all.any { it.is(w) } }
                String text = figures*.text.join(" "), unit = (text =~ /\p{L}+/).collect { it as String }.find { UnitOfMeasure.of(it) }
                def m = BOTH.matcher(text.replaceAll(/\p{L}+\.?/, " ").trim())
                if (!own || !m.matches() || !(m.group(2).contains("+") || part.is(all) && column.at.text =~ /(?i)\b(?:free|sch)/)) continue
                List<Word> read = [(m.group(1) + "+" + m.group(3)).replace(",", ""), unit].findAll().collect { new Word(text: it, x1: own[0].x1, x2: own[0].x2, size: own[0].size) }
                out = out.collectMany { it.is(figures[0]) ? read : [it] }.findAll { w -> !figures.any { it.is(w) } }
                break
            }
        }
        return out
    }

    /** "10 KG" may stand left of its heading, where the name ends. A gap in front tells it from a pack size in the name. */
    private static List<Word> withoutFigures(List<Word> name, BillTable table) {
        def figure = { Word w -> FIGURE.matcher(w.text).matches() || table?.roleOf(w) == Role.QTY && WITH_FREE.matcher(w.text).matches() }
        for (int i = 1; i < name.size(); i++)
            if (name[i].x1 - name[i - 1].x2 > name[i].size && name.drop(i).every { figure(it) || UnitOfMeasure.of(it.text) } && figure(name[i])) return name.take(i)
        return name
    }

    /** A quantity has the unit beside it, else the one of its heading, else the one in the column of units if no other quantity stands closer to that. */
    private static void unitsByHeading(List<Figure> figures, List<Word> words, BillTable table) {
        if (table == null) return
        List<Figure> quantities = figures.findAll { it.value > 0.0G && it.role in [Role.QTY, Role.OTHER_QTY] && !it.unit }
        quantities.each { it.unit = table.headingUnit(it.word) }
        Word unit = words.find { table.roleOf(it) == Role.UNIT && UnitOfMeasure.of(it.text) }
        Figure closest = unit ? quantities.findAll { !it.unit }.min { Math.max(it.word.x1 - unit.x2, unit.x1 - it.word.x2) } : null
        if (closest) closest.unit = UnitOfMeasure.of(unit.text)
    }
    /** Some bills print the unit below the quantity, on its own; "500 GM" or "Tin" in the second row of a name is not it. */
    private static void unitsBelow(List<Figure> figures, List<Row> rows, int i, BillTable table) {
        if (table == null) return
        List<Word> under = rows.drop(i + 1).takeWhile { it.y - rows[i].y <= 20.0f && !it.words.any { w -> !w.text.contains('%') && FIGURE.matcher(w.text).matches() && !table.inName(w) } }*.cells.flatten() as List<Word>
        figures.findAll { it.role in [Role.QTY, Role.OTHER_QTY] && !it.unit }.each { f -> f.unit = under.findAll { table.columnOf(it).is(table.columnOf(f.word)) && !(it.text =~ /\d/) && (it.overlaps(f.word) || !table.inName(it)) }.findResult { UnitOfMeasure.of(it.text) } }
    }
    /** KG for "60.00/Kg", for "Kg" in the column "per", and for the heading "Rate/Kg". */
    private static String unitOfRate(Figure rate, List<Word> words, BillTable table) {
        if (rate.unit || table == null) return rate.unit
        return words.findAll { table.roleOf(it) == Role.PER }.findResult { UnitOfMeasure.of(it.text) } ?: table.headingUnit(rate.word)
    }

    private static Word hsnOf(List<Word> words, BillTable table) {
        def inColumn = table?.has(Role.HSN) ? words.find { table.roleOf(it) == Role.HSN && it.text ==~ /\d{4}(?:\.?\d{2}){0,2}|\d{5}|\d{7}/ } : null
        // A year is not an HSN code.
        return inColumn ?: words.find { HSN.matcher(it.text).matches() && !(it.text.length() == 4 && (it.text as int) in 1900..2100) && (table == null || table.roleOf(it) == Role.NAME && !table.has(Role.HSN)) }
    }
    private static String hsnBelow(Row next) { def m = next ? HSN_BELOW.matcher(next.text) : null; m?.find() ? m.group(1) : null }

    private static List<Figure> figuresOf(List<Word> words, BillTable table) {
        List<Figure> out = []
        words.eachWithIndex { w, i ->
            def m = FIGURE.matcher(table?.roleOf(w) == Role.QTY ? w.text.replaceFirst(WITH_FREE, '$1') : w.text)
            String unit = UnitOfMeasure.of(w.text), glued = m.matches() ? UnitOfMeasure.of(m.group(5)) : null
            if (m.matches() && (glued || !m.group(5)) && m.group(1).length() <= 12) {
                out << new Figure(value: new BigDecimal(m.group(1).replace(",", "") + (m.group(2) ?: "")), percent: m.group(3) || m.group(4), money: m.group(2)?.length() == 3, unit: glued, role: table?.roleOf(w), word: w)
            } else if (out && words[i - 1].is(out[-1].word)) {
                if (w.text ==~ /\)?%\)?/) out[-1].percent = true
                // the unit of a rate ("per KG") is not the unit of the quantity
                else if (unit && (!out.any { it.unit } || out[-1].role in [Role.QTY, Role.OTHER_QTY]) && !(table != null && (table.roleOf(w) in [Role.UNIT, Role.PER] || out[-1].role in [Role.RATE, Role.RATE_WITH_GST]))) out[-1].unit = unit
            }
        }
        return out
    }

    /** The two figures that, multiplied, give a third one; the heading, the units and the order choose when several do. */
    private static Sum workOut(List<Figure> figures, List<Word> words, BillTable table) {
        List<Figure> values = figures.findAll { !it.percent && it.value > 0.0G && !(it.role in [Role.SERIAL, Role.CODE, Role.PER]) }
        List<Figure> percents = figures.findAll { it.percent || it.role == Role.GST && it.value <= 40.0G }, off = figures.findAll { it.value > 0.0G && it.role == Role.DISCOUNT }
        BigDecimal each = figures.find { it.role == Role.PER && it.value > 0.0G }?.value ?: 1.0G
        boolean qtyFirst = table == null || table.qtyFirst
        // No discount, one of them, or all one after the other; "10" without a % sign may be rupees, percent or rupees for each.
        List<Figure> cuts = off ?: (table?.has(Role.DISCOUNT) ? [] : percents)
        List<List> ways = [[[], 'printed']] + cuts.collectMany { [[[it], 'printed'], [[it], 'percent'], [[it], 'each']] } + (off.size() > 1 ? [[off, 'printed'], [off, 'percent']] : [])
        def after = { BigDecimal gross, List<Figure> less, String how, BigDecimal pieces ->
            less.inject(gross) { BigDecimal left, Figure d -> how == 'percent' || d.percent || table?.columnOf(d.word)?.at?.text?.contains("%") ? left - left * d.value / 100.0G : left - d.value * (how == 'each' ? pieces : 1.0G) } as BigDecimal
        }
        Sum best = null
        for (q in values) for (r in values) {
            if (q.is(r) || q.role in NOT_QTY || r.role in NOT_RATE) continue
            // "Rate/Qtl" with the quantity in KG
            BigDecimal ofUnit = q.unit ? UnitOfMeasure.factor(unitOfRate(r, words, table), q.unit) : null
            for (per in ofUnit ? [each * ofUnit, each] : [each]) {
                BigDecimal gross = q.value * r.value / per
                int points = (q.unit ? 3 : 0) + pointsOf(q.role, [(Role.QTY): 3, (Role.UNIT): 3, (Role.OTHER_QTY): 0]) + pointsOf(r.role, [(Role.RATE): 3, (Role.RATE_WITH_GST): 0]) +
                    ((q.word.x1 < r.word.x1) == qtyFirst ? 2 : 0) + (q.money ? 0 : 1) + (r.money ? 1 : 0)
                for (a in values) {
                    if (a.is(q) || a.is(r) || a.role in NOT_AMOUNT || a.value > gross * 1.45G) continue
                    // without a heading a larger sum behind the amount must be the one with GST
                    if (table == null && values.any { it.money && !it.is(q) && !it.is(r) && it.word.x1 > a.word.x1 && it.value > a.value * 1.45G }) continue
                    int here = points + pointsOf(a.role, [(Role.TAXABLE): 3, (Role.AMOUNT): 2, (Role.TOTAL): 1, (Role.GST_AMOUNT): -3])
                    BigDecimal near = (a.value * 0.01G).min(1.0G).max(0.01G)
                    for (way in ways) {
                        List<Figure> less = way[0] as List<Figure>
                        if (less.any { it.is(a) || it.is(q) || it.is(r) }) continue
                        BigDecimal net = after(gross, less, way[1] as String, q.value / per)
                        // With a rate: only the amount with GST is printed.
                        for (g in [null] + percents) {
                            if (g != null && (g.is(a) || g.is(q) || g.is(r) || less.any { it.is(g) })) continue
                            // A rate that is already net fits to the paisa; 5 % off and 5 % GST on come close to the same.
                            if (less && g != null && (gross - a.value).abs() <= 0.01G) continue
                            BigDecimal taxable = net, apart = (taxable * (1.0G + (g?.value ?: 0.0G) / 100.0G) - a.value).abs()
                            int all = here + (less ? 0 : off ? -4 : 1) - (g == null ? 0 : 2) + (apart <= 0.01G ? 1 : 0)
                            if (apart > (less && g != null ? near.min(0.05G) : near) || (best != null && all < best.points)) continue
                            if (best != null && all == best.points) {
                                if (q.value != best.quantity.value) best.unclear = true
                                if (!(best.unclear && r.money && !q.money && best.quantity.money)) continue
                            }
                            if (g == null) taxable = a.value
                            best = new Sum(quantity: q, rate: r, less: less, each: per, points: all, taxable: paise(taxable), discount: less ? paise(gross - taxable) : 0.0G, unclear: best != null && all == best.points && best.unclear)
                        }
                    }
                }
            }
        }
        // Nothing but the order tells them apart.
        if (best != null && table == null && !best.quantity.unit && best.quantity.money == best.rate.money && best.quantity.value != best.rate.value) best.unclear = true
        // A rate with GST in it: the column with the amount before GST is the one that counts.
        Figure before = best ? values.find { it.role == Role.TAXABLE && !it.is(best.quantity) && !it.is(best.rate) && it.value < best.taxable } : null
        if (before && (percents*.value + FULL_RATES).any { (before.value * (1.0G + it / 100.0G) - best.taxable).abs() <= (before.value * 0.002G).min(1.0G).max(0.05G) }) {
            best.taxable = before.value
            best.hadGst = true
        }
        return best
    }
    private static int pointsOf(Role role, Map<Role, Integer> points) { role == null || role == Role.OTHER ? 0 : points.containsKey(role) ? points[role] : -3 }

    private static LineDraft lineOf(Sum sum, List<Figure> figures, BillTable table) {
        List<Figure> values = figures.findAll { !it.percent }, money = values.findAll { it.money } ?: values
        if (sum != null) {
            BigDecimal quantity = short2(sum.quantity.value), exact = sum.hadGst ? sum.taxable.divide(sum.quantity.value, 6, java.math.RoundingMode.HALF_UP) : sum.rate.value.divide(sum.each, 6, java.math.RoundingMode.HALF_UP)
            // The books keep 2 decimals of a rate: round up, and the difference goes off as discount, so that the amount stays the one on the bill.
            BigDecimal rate = exact.setScale(2, java.math.RoundingMode.UP), discount = rate != exact || sum.hadGst ? paise(quantity * rate - sum.taxable).max(0.0G) : sum.discount
            return new LineDraft(workedOut: true, quantity: quantity, rate: rate, discount: discount, taxable: sum.taxable, amount: money[-1].value,
                gstRate: rateOf(sum.taxable, figures.findAll { f -> f.role != Role.DISCOUNT && !sum.less.any { it.is(f) } && !f.is(sum.quantity) && !f.is(sum.rate) }))
        }
        def under = { Role... roles -> roles.findResult { role -> values.find { it.role == role } } }
        Figure quantity = values.find { it.unit } ?: under(Role.QTY, Role.OTHER_QTY) ?: values.find { !it.money }
        Figure rate = under(Role.RATE) ?: money.find { !it.is(quantity) }, amount = under(Role.TAXABLE, Role.AMOUNT, Role.TOTAL) ?: money[-1]
        return new LineDraft(quantity: quantity ? short2(quantity.value) : null, rate: rate ? paise(rate.value) : null, taxable: amount.value, amount: money[-1].value, gstRate: rateOf(amount.value, figures.findAll { !(it.role in [Role.DISCOUNT]) }))
    }
    private static BigDecimal paise(BigDecimal n) { n.setScale(2, java.math.RoundingMode.HALF_UP) }
    private static BigDecimal short2(BigDecimal n) { n.scale() > 2 ? UnitOfMeasure.plain(n) : n }

    /** The rate that gives the tax on the line, else the first one; CGST and SGST printed side by side count together. */
    private static BigDecimal rateOf(BigDecimal taxable, List<Figure> figures) {
        List<BigDecimal> rates = figures.findAll { (it.percent || it.role == Role.GST) && it.value <= 40.0G }*.value, charged = rates.findAll { it > 0.0G } ?: rates
        for (Figure total : figures.findAll { !it.percent && it.value > taxable }) {
            BigDecimal tax = total.value - taxable, near = (taxable * 0.002G).min(1.0G).max(0.05G)
            BigDecimal fits = (charged ? charged + charged.collect { it * 2.0G } : FULL_RATES).find { it <= 40.0G && (taxable * it / 100.0G - tax).abs() <= near }
            if (fits != null) return UnitOfMeasure.plain(fits)
        }
        if (!charged) return null
        boolean halves = charged.size() > 1 && charged[0].compareTo(charged[1]) == 0 && HALF_RATES.any { it.compareTo(charged[0]) == 0 }
        return UnitOfMeasure.plain(halves ? charged[0] * 2.0G : charged[0])
    }

    /** From the table of tax per HSN code, else from the tax rows of the bill when all of it has one rate. */
    private static BigDecimal rateElsewhere(LineDraft line, List<Row> rows) {
        def summary = rows.findAll { it.words.size() > 2 && line.hsn && it.words[0].text == line.hsn }.collect { figuresOf(it.words.drop(1), null) }.findAll { it.any { !it.percent } }
        def found = summary.collect { f -> rateOf(f.find { !it.percent }.value, f) }.findAll().collect { UnitOfMeasure.plain(it) }.toSet()
        if (found.size() == 1) return found[0]
        Map<String, Set> perTax = [:].withDefault { [] as Set }
        rows.each { def m = TAX_OF_BILL.matcher(it.text); while (m.find()) perTax[m.group(1).toUpperCase()] << UnitOfMeasure.plain(new BigDecimal(m.group(2))) }
        if (perTax.any { it.value.size() > 1 }) return null
        if (perTax.containsKey('I')) return perTax.size() == 1 ? perTax['I'][0] as BigDecimal : null
        return perTax.containsKey('C') ? (perTax['C'][0] as BigDecimal) * 2.0G : null
    }

    /** The name stands a little above or below the figures. */
    private static String nameAround(List<Row> rows, int i, BillTable table) {
        def apart = { Row a, Row b -> (a.y - b.y).abs() }
        def figures = rows.findAll { !it.words.every { w -> table.inName(w) } }
        return rows.findAll { it.words && !(it in figures) && apart(it, rows[i]) <= 16.0f && it.text =~ /[A-Za-z]{3}/ && figures.every { f -> apart(it, rows[i]) <= apart(it, f) } }*.text.join(" ").replaceAll(/\s+/, " ").trim()
    }

    /** Continuation line (product notes / description in a smaller font on real bills), kept apart from the name. */
    private static String descriptionOf(Row next, BillTable table) {
        String text = next?.text?.trim()
        if (!text || (table?.has(Role.NAME) && !next.words.every { table.inName(it) }) || hsnOf(next.words, null) || AMOUNT.matcher(text).find() || BillTextParser.looksLikeLabel(text)) return null
        if (PAYMENT_ROW.matcher(text).find() || TOTAL_ROW.matcher(text).find()) return null
        return text ==~ /^[A-Za-z][A-Za-z0-9\s,.\-()\/]{1,50}$/ ? text.replaceAll(/\s+/, " ") : null
    }

    static List<BigDecimal> extractAllAmounts(String s) {
        def out = [], m = AMOUNT.matcher(s)
        while (m.find()) out << new BigDecimal(m.group(1).replace(",", ""))
        return out
    }
}
