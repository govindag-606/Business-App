package com.trading.app.service

import com.trading.app.dto.BillDraftDTO
import com.trading.app.dto.BillDraftDTO.LineDraft
import com.trading.app.entity.ledger.TransactionType
import com.trading.app.service.BillRows.Row
import com.trading.app.service.BillRows.Word

import java.time.LocalDate
import java.util.regex.Pattern

/**
 * Pure regex/string parser for Indian GST invoice text.
 * Stateless, no Spring, no I/O — can be tested with a text fixture.
 *
 * All methods take a List<String> (lines) so they can look at label + value pairs
 * that get flattened onto separate lines by PDF text extraction.
 */
class BillTextParser {

    // ── Patterns ────────────────────────────────────────────────────────────
    static final Pattern GSTIN = ~/\b(\d{2}[A-Z]{5}\d{4}[A-Z][1-9A-Z]Z[0-9A-Z])\b/
    // 05-07-2026, 05/07/26, 05.07.2026, 2026-07-05, 5 Jul 2026, 1st Jan 27, 5-JUL-26, July 5, 2026
    private static final Pattern DATE_CANDIDATE =
        ~/(?i)(?<![\d.\/\-])(?:(\d{4})-(\d{1,2})-(\d{1,2})|(\d{1,2})([\/\-.])(\d{1,2})\5(\d{4}|\d{2})|(\d{1,2})(?:st|nd|rd|th)?[\s\/\-.,]{1,2}([a-z]{3,9})[\s\/\-.,']{1,2}(\d{4}|\d{2})|([a-z]{3,9})\.?\s(\d{1,2})(?:st|nd|rd|th)?,?\s(\d{4}))(?!\d)/
    private static final List<String> MONTHS = ["january", "february", "march", "april", "may", "june", "july", "august", "september", "october", "november", "december"]
    // Grand total keyword variants (case-insensitive). Multi-line safe: value can be on next line.
    // Plain "total" is intentionally lowest-priority — many item rows also say "Total Qty" etc.
    // Priority ranking is in `findGrandTotal`.
    private static final Pattern GRAND_TOTAL_LABEL =
        ~/(?i)(grand\s*total|amount\s*payable|net\s*payable|net\s*amount|invoice\s*total|total\s*amount(?!\s*\(in\s*words|\s*in\s*words)|total\s*(?:invoice)?\s*value|amount\s*chargeable(?!\s*\(in\s*words|\s*in\s*words)|\btotal\b)/
    private static final Pattern MONEY_PAID = ~/(?i)\b(paid|received|recd|advance|refund)\b/
    private static final Pattern PHONE = ~/(?:\+?91[\s\-]?)?[6-9]\d{9}/

    // ── Main entry ───────────────────────────────────────────────────────────

    /**
     * Parse extracted text into a partial draft. Direction / party / lines / totals populated.
     * partyId, matchedProductName etc. left null — service fills those from DB matching.
     */
    static BillDraftDTO parse(String rawText, String firmGstin) { parse([BillRows.ofText(rawText.split(/\r?\n/) as List<String>)], firmGstin) }

    static BillDraftDTO parse(List<List<Row>> pages, String firmGstin) {
        def draft = new BillDraftDTO(draftId: UUID.randomUUID().toString(), warnings: [] as List<String>, lines: [] as List<LineDraft>)
        List<Row> rows = goods(draft, pages)
        def lines = rows*.text
        String rawText = lines.join("\n")
        draft.rawText = rawText
        BillLineItems.withRates(draft.lines, rows)

        def gstins = findAllGstins(rawText)
        detectDirection(draft, gstins, firmGstin, rawText)
        extractParty(draft, gstins, firmGstin, lines)
        if (draft.partyGstin) draft.partyName = nameAbove(rows, draft.partyGstin)?.take(255) ?: draft.partyName
        draft.invoiceNumber = numberOf(rows) ?: findInvoiceNumber(lines)
        draft.invoiceDate = besideOrBelow(rows, [INVOICE_DATE, PLAIN_DATE]) { String text, boolean own -> !own && text =~ /(?i)\b(?:dated?|dt)\b/ ? null : pickDate(text) } ?: findInvoiceDate(lines)
        draft.billTotal = findGrandTotal(lines) ?: findGrandTotal(pages.sum()*.text) ?: 0.0G
        return draft
    }

    /** The lines of all pages that belong to the bill; page 2 may go on, or be another copy, an e-way bill or another bill. Returns the rows of those pages. */
    private static List<Row> goods(BillDraftDTO draft, List<List<Row>> pages) {
        BillTable heading = BillTable.find(pages[0])
        List<Row> rows = pages[0]
        draft.lines = BillLineItems.read(rows, draft.warnings, heading)
        pages.eachWithIndex { page, n ->
            if (n == 0) return
            List<String> notes = []
            def own = BillTable.find(page)
            def found = BillLineItems.read(page, notes, own ?: heading?.goingOn())
            String last = draft.lines ? draft.lines[-1].serial : null, start = found.find { it.serial }?.serial
            boolean counts = last && start && (start as int) == (last as int) + 1
            // terms and conditions have numbers too, but they begin with 1
            def more = found.findAll { it.workedOut || (it.hsn || it.unit || it.serial && counts) && it.quantity && it.rate }
            def same = { LineDraft a, LineDraft b -> a.hsn == b.hsn && a.rawName == b.rawName && a.quantity == b.quantity && a.amount == b.amount }
            def fresh = more.findAll { one -> !draft.lines.any { same(one, it) || !one.workedOut && one.hsn == it.hsn && one.quantity == it.quantity && (one.rawName == it.rawName || one.amount == it.amount) } }
            String first = more.find { it.serial }?.serial, number = numberOf(pages[0]), other = numberOf(page)
            boolean next = last && first && (first as int) == (last as int) + 1
            if (!fresh && !next) return
            boolean goesOn = !(number && other && number != other) && (!draft.lines || (last && first ? next : fresh.size() == more.size() && !rows.any { it.text =~ /(?i)\b(grand\s*total|net\s*(payable|amount)|amount\s*(payable|chargeable))|^\W*total\b(?!.*(carried|c\/[fo]))/ }))
            if (goesOn) { draft.lines.addAll(more); draft.warnings.addAll(notes); rows = rows + page }
            else draft.warnings << ("Page ${n + 1} has goods that are not in the lines below (${(fresh ?: more)*.rawName.take(3).join(', ')}). If it is another bill, upload it on its own." as String)
        }
        List<Integer> serials = [0] + draft.lines*.serial.findAll()*.toInteger()
        def gaps = (1..<serials.size()).findAll { serials[it] > serials[it - 1] + 1 }.collect { int i -> serials[i] - serials[i - 1] > 2 ? "${serials[i - 1] + 1} to ${serials[i] - 1}" : "${serials[i] - 1}" }
        if (gaps) draft.warnings << ("Line ${gaps.join(', ')} of the bill could not be read. Check that nothing is missing below." as String)
        return rows
    }

    // ── Values by their place ────────────────────────────────────────────────

    private static final Pattern INVOICE_NUMBER = ~/(?i)\b(?:tax\s*)?(?:invoice|bill|inv)\b\.?\s*(?:no|number|num|#)(?![a-z])/
    private static final Pattern DOCUMENT_NUMBER = ~/(?i)\b(?:voucher|document|doc)\b\.?\s*(?:no|number|num|#)(?![a-z])/
    private static final Pattern INVOICE_DATE = ~/(?i)\b(?:invoice|bill|inv|document|doc)\b\.?\s*(?:date|dt)\b|\bdate\s*of\s*(?:invoice|bill|issue)\b/
    private static final Pattern PLAIN_DATE = ~/(?i)^\W*(?:dated?|dt)\b(?!\W*(?:(?:and|&)?\W*time\W*)?of\b)/
    // Dates that are not the date of the bill.
    private static final Pattern OTHER_DATE = ~/(?i)\b(?:due|order|delivery|challan|ack\w*|valid\w*|way|expiry|lr|gr|po|p\.\s*o\.?|purchase|dispatch|despatch)\b[^\d]{0,12}\b(?:dated?|dt|upto|till)\b|\bdate\W*(?:(?:and|&)?\W*time\W*)?of\s*(?:supply|removal|delivery|dispatch|preparation)\b/
    private static final Pattern SPACED_SLASH = ~/(?<=[A-Za-z\d])\s*\/\s*(?=[A-Za-z]{0,6}\d)(?!(?:0?[1-9]|[12]\d|3[01])[\/\-](?:0?[1-9]|1[0-2])[\/\-]\d{2,4})/

    /** Right at its label any code with a digit is the number: letters, digits, - and / (GST rule 46: at most 16). In a cell of its own the code comes first: "30 Days" is none. */
    private static String numberAt(String text, boolean own) {
        List<String> parts = SPACED_SLASH.matcher(text.replaceFirst(/^[\s:.\-#]+/, "")).replaceAll("/").split(/\s+/) as List
        def isNumber = { String it -> it ==~ /(?i)[a-z0-9\/\-]{1,20}/ && it =~ /\d/ && !GSTIN.matcher(it).find() && !(DATE_CANDIDATE.matcher(it).matches() && pickDate(it)) && !(it ==~ /[6-9]\d{9}/) }
        if (own) return parts.find(isNumber)
        return isNumber(parts[0]) && (parts.size() == 1 || parts[1] =~ /(?i)^\W*(?:dated?|dt)\b/) ? parts[0] : null
    }
    private static String numberOf(List<Row> rows) { besideOrBelow(rows, [INVOICE_NUMBER, DOCUMENT_NUMBER]) { String text, boolean own -> numberAt(text, own) } }

    /** The value right of a label, else the one below it, in the same column of the page. */
    private static <T> T besideOrBelow(List<Row> rows, List<Pattern> labels, Closure<T> pick) {
        for (label in labels) for (int i = 0; i < rows.size(); i++) {
            List<Word> cells = rows[i].cells
            for (int c = 0; c < cells.size(); c++) {
                def m = label.matcher(cells[c].text)
                if (!m.find() || cells[c].text.substring(0, m.start()) =~ /(?i)(e-?\s*way|way|ack\w*|challan|order|ref\w*|original|against)\W*$/) continue
                T value = pick(cells[c].text.substring(m.end()), true)
                if (value == null && c + 1 < cells.size() && !(cells[c + 1].text =~ /(?i)\b(no|number|dated?|dt)\b/)) value = pick(cells[c + 1].text, false)
                for (int j = i + 1; value == null && j < rows.size() && j <= i + 2; j++) {
                    def below = rows[j].cells.find { it.x1 < cells[c].x2 && cells[c].x1 < it.x2 }
                    if (below) value = pick(below.text, false)
                }
                if (value != null) return value
            }
        }
        return null
    }

    /** The name over this GSTIN, looking only at its own side of the page: seller and buyer often stand next to each other. */
    private static String nameAbove(List<Row> rows, String gstin) {
        int at = rows.findIndexOf { it.text.toUpperCase().contains(gstin) }
        Word cell = at < 0 ? null : rows[at].cells.find { it.text.toUpperCase().contains(gstin) }
        if (cell == null || rows[at].cells.size() == 1 && at == 0) return null
        def side = rows.take(at + 1).collect { row ->      // a name in wide letters is still one name
            row.cells.findAll { (it.x1 - cell.x1).abs() <= 12.0f || it.overlaps(cell) }.inject([]) { List all, Word c -> all && c.x1 - all[-1].x2 <= 2.5f * c.size ? all[0..<-1] + new Word(text: all[-1].text + " " + c.text, x1: all[-1].x1, x2: c.x2) : all + c }*.text.join("  ")
        }
        return findFirmNameAboveGstin(side, gstin)?.replaceFirst(/[\s:,\-]+$/, "")
    }

    // ── GSTIN + direction ────────────────────────────────────────────────────

    static List<String> findAllGstins(String text) {
        def out = [] as LinkedHashSet<String>
        def m = GSTIN.matcher(text)
        while (m.find()) out << m.group(1)
        return out.toList()
    }

    static void detectDirection(BillDraftDTO draft, List<String> gstins,
                                 String firmGstin, String text) {
        if (!firmGstin) throw new IllegalStateException("Firm GSTIN required")
        def firmFound = gstins.any { it.equalsIgnoreCase(firmGstin) }
        def others = gstins.findAll { !it.equalsIgnoreCase(firmGstin) }

        if (!firmFound) {
            // Bill doesn't mention firm GSTIN at all — reject.
            throw new IllegalArgumentException(
                "Firm GSTIN (${firmGstin}) not found on this bill. " +
                "Either the bill is for a different firm, or the GSTIN under Settings, Your firm is wrong.")
        }

        if (others.isEmpty()) {
            // B2C: only firm GSTIN present. Firm is seller → SALE.
            draft.direction = TransactionType.SALE
            draft.directionReason = "Only firm GSTIN present → B2C sale (customer unregistered)"
            return
        }

        // Two or more GSTINs — use position: whichever appears first is seller.
        int firmPos = text.toUpperCase().indexOf(firmGstin.toUpperCase())
        int otherPos = text.toUpperCase().indexOf(others[0].toUpperCase())
        if (firmPos < 0 || otherPos < 0) {
            draft.direction = TransactionType.SALE
            draft.directionReason = "Could not locate GSTINs precisely; defaulting to SALE"
            return
        }
        if (firmPos < otherPos) {
            draft.direction = TransactionType.SALE
            draft.directionReason = "Firm GSTIN appears first (seller position) → SALE"
        } else {
            draft.direction = TransactionType.PURCHASE
            draft.directionReason = "Firm GSTIN appears after other party → PURCHASE"
        }
        if (gstins.size() > 2) {
            draft.warnings << "Multiple non-firm GSTINs (${gstins.size() - 1}) detected — used the first one."
        }
    }

    // ── Party ────────────────────────────────────────────────────────────────

    /** Extract party name (and GSTIN if present) from labelled sections. */
    static void extractParty(BillDraftDTO draft, List<String> gstins,
                              String firmGstin, List<String> lines) {
        def partyGstin = gstins.find { !it.equalsIgnoreCase(firmGstin) }
        draft.partyGstin = partyGstin
        draft.partyState = partyGstin?.substring(0, 2)

        // Direction matters: for PURCHASE, party = the SELLER (top of bill, near its GSTIN).
        // For SALE, party = the BUYER (labeled "Bill to / Buyer / Consignee / Customer").
        // For B2B we always have partyGstin — walk back from that line and pick the closest
        // firm-name-shaped line. Skips address, IRN, Ack, State, PAN, CIN, FSSAI noise.
        if (partyGstin) {
            draft.partyName = findFirmNameAboveGstin(lines, partyGstin)?.take(255)
        }

        // B2C sale (no party GSTIN) → find via label section.
        if (!draft.partyName) {
            String name = findValueNearLabel(lines,
                [~/(?i)^\s*(customer\s*details|bill\s*to|buyer|billed\s*to|consignee|to)\s*(?:\([^)]*\))?\s*[:.]?\s*$/,
                 ~/(?i)(customer\s*details|bill\s*to|buyer|billed\s*to|consignee)\s*(?:\([^)]*\))?\s*[:.]/],
                5)
            if (name) draft.partyName = name.take(255)
        }
    }

    /** Find value on same line as label OR on subsequent lines (skipping other labels). Used for section-aware extraction. */
    static String findValueNearLabel(List<String> lines,
                                     List<Pattern> labelPatterns,
                                     int maxLookahead) {
        for (int i = 0; i < lines.size(); i++) {
            def line = lines[i]
            for (Pattern lp : labelPatterns) {
                def m = lp.matcher(line)
                if (m.find()) {
                    // If label was mid-line, take remainder after match ONLY if it's not another label
                    def rest = line.substring(m.end()).trim()
                    if (rest && !isNoiseValue(rest) && !looksLikeLabel(rest)) {
                        return firstMeaningfulToken(rest)
                    }
                    // Otherwise look at subsequent lines (skip label-only lines)
                    for (int j = 1; j <= maxLookahead && i + j < lines.size(); j++) {
                        def next = lines[i + j].trim()
                        if (next && !isNoiseValue(next) && !looksLikeLabel(next)) {
                            return firstMeaningfulToken(next)
                        }
                    }
                }
            }
        }
        return null
    }

    /** Some values are known noise like ":", "-", or an address line — accept but truncate. */
    private static boolean isNoiseValue(String s) {
        return s.trim().length() < 2
    }

    /** Detect if a line is itself a label (ends with ':' or matches known labels). */
    static boolean looksLikeLabel(String s) {
        def t = s.trim().toLowerCase()
        if (t.endsWith(":")) return true
        return t ==~ /(bill(ing)?\s*address|ship(ping)?\s*address|dispatch\s*from|place\s*of\s*supply|customer\s*details|bill\s*to|buyer|invoice\s*(no|number|#|date)|gstin|state|pincode|fssai\s*no|mobile|email|phone).*?/
    }

    /** From a table-flattened line, take the leading name/phrase before any digit-leading token. */
    private static String firstMeaningfulToken(String s) {
        def t = s.trim()
        if (!t) return null
        // Split by any whitespace; take contiguous purely-alphabetic tokens (allow dot/hyphen).
        def tokens = t.split(/\s+/)
        def result = []
        for (String tok : tokens) {
            if (tok ==~ /[A-Za-z][A-Za-z.\-']*/) {
                result << tok
            } else {
                break  // stop at first digit-leading or symbol token (address, GSTIN, phone)
            }
        }
        def out = result.join(" ").trim()
        // Fallback: 2+ spaces column split if nothing captured
        return out ?: t.split(/\s{2,}/)[0].trim()
    }

    // Firm-shape hints. When any of these appear in a candidate line it's very likely
    // a company name (not an address, code, or label).
    private static final Pattern FIRM_SUFFIX = ~/(?i)\b(pvt\.?\s*ltd|private\s+limited|limited|ltd\.?|llp|inc\.?|corp(?:oration)?|company|co\.?|traders?|trading|enterprises?|industries|products|agencies?|associates?|sons|bros|brothers|foods?|oils?|mills|group|international|exports?|imports?|marketing|services)\b/
    // Address / non-name markers. If present → skip the line as firm-name candidate.
    private static final Pattern ADDRESS_MARKER = ~/(?i)\b(road|street|floor|marg|bazar|bazaar|nagar|colony|sector|plot|house|mohalla|lane|gali|block|building|survey\s*no|opp\.?|near|behind|next\s*to|pin|pincode|p\.?o\.?|p\.?b\.?|po\s*box|dcm|ajmer|jaipur|agra|kolkata|mumbai|chennai|delhi|hyderabad|bangalore|bengaluru|pune|ahmedabad|surat|jamnagar|kachchh|gandhidham|survey)\b/
    // Lines whose *first token* is one of these labels — treat as noise for name detection.
    private static final Pattern NAME_LINE_LABEL_PREFIX = ~/(?i)^\s*(state|gstin|gstin\/uin|pan|pan\s*no|cin|cin\s*no|fssai|fssai\s*no|phone|mobile|tel|e-?mail|email|irn|ack|reference|ref|buyer'?s?\s*order|dispatch|delivery|terms|motor|vehicle|bill\s*of|billed|consignee|shipped|ship\s*to|bill\s*to|customer|invoice|dated?|place\s*of|mode|transporter|eway|e-way|way\s*bill|ackno)\b/

    /**
     * Walk up from the GSTIN line and return the first line whose FIRST COLUMN (split on 2+ spaces)
     * looks like a firm name. Handles PDF layouts where columns are flattened into one line.
     */
    static String findFirmNameAboveGstin(List<String> lines, String gstin) {
        if (!gstin) return null
        def upperGstin = gstin.toUpperCase()
        int idx = -1
        for (int i = 0; i < lines.size(); i++) {
            if (lines[i].toUpperCase().contains(upperGstin)) { idx = i; break }
        }
        if (idx < 0) return null

        // First pass: prefer lines with firm-suffix keywords. Wide lookback because
        // PDFBox-flattened e-invoice headers (Ack/IRN/E-Way blocks) can be 20+ lines tall.
        for (int j = idx - 1; j >= Math.max(0, idx - 25); j--) {
            def col = firstColumn(lines[j])
            if (isFirmNameShape(col, /*requireSuffix*/ true)) return col
        }
        // Fallback: any non-noise, non-address candidate line (shorter reach — noisier).
        for (int j = idx - 1; j >= Math.max(0, idx - 15); j--) {
            def col = firstColumn(lines[j])
            if (isFirmNameShape(col, /*requireSuffix*/ false)) return col
        }
        return null
    }

    /** Split a table-flattened line on 2+ spaces; return the first non-empty column, trimmed. */
    static String firstColumn(String line) {
        if (!line) return ""
        def cols = line.trim().split(/\s{2,}/)
        return cols.length > 0 ? cols[0].trim() : ""
    }

    /**
     * Firm-name shape: 3+ chars, has letters, not a labelled/coded/address line.
     * If `requireSuffix`, must also contain a company suffix (Ltd, Traders, Enterprises, …).
     */
    static boolean isFirmNameShape(String s, boolean requireSuffix) {
        if (!s || s.length() < 3) return false
        // Must have some letters and not be mostly digits/punctuation.
        int letters = s.replaceAll(/[^A-Za-z]/, "").length()
        if (letters < 3) return false
        if (letters * 2 < s.length()) return false   // <50% letters → probably code/address
        // Skip lines whose FIRST TOKEN is a known field label.
        if (NAME_LINE_LABEL_PREFIX.matcher(s).find()) return false
        // Skip lines that look like postal addresses.
        if (ADDRESS_MARKER.matcher(s).find()) return false
        // Skip lines that start with a digit or a quote (address-y).
        char c0 = s.charAt(0)
        if (Character.isDigit(c0) || c0 == '"' || c0 == '\'' || c0 == '(') return false
        // Strong preference for firm-suffix lines.
        if (FIRM_SUFFIX.matcher(s).find()) return true
        if (requireSuffix) return false
        // Weak fallback: uppercase or title-case, 2+ words.
        def words = s.split(/\s+/).findAll { it.length() > 1 }
        return words.size() >= 2
    }

    // ── Invoice number ───────────────────────────────────────────────────────

    static String findInvoiceNumber(List<String> lines) {
        def labelRe = ~/(?i)invoice\s*(?:no|number|#)|bill\s*(?:no|number|#)|inv\s*(?:no|number|#)/
        for (int i = 0; i < lines.size(); i++) {
            def line = lines[i]
            def m = labelRe.matcher(line)
            if (!m.find()) continue

            // Same-line: try text after the label
            def rest = line.substring(m.end()).replaceFirst(/^[\s:.]+/, "").trim()
            def sameLine = pickInvoiceToken(rest)
            if (sameLine) return sameLine

            // Value flattened to next line(s)
            for (int j = 1; j <= 3 && i + j < lines.size(); j++) {
                def cand = pickInvoiceToken(lines[i + j])
                if (cand) return cand
            }
        }
        return null
    }

    /** From free text, return the first token that looks like an invoice number. */
    private static String pickInvoiceToken(String s) {
        if (!s) return null
        // Split by whitespace, skip anything looking like GSTIN/phone/date/pure label
        def toks = s.split(/\s+/).findAll { it.trim() }
        for (String tok : toks) {
            if (tok.length() < 2 || tok.length() > 40) continue
            if (GSTIN.matcher(tok).matches()) continue
            if (PHONE.matcher(tok).matches()) continue
            if (tok.toLowerCase() in ["invoice","date","no","number","bill","inv","gstin","fssai"]) continue
            if (DATE_CANDIDATE.matcher(tok).matches()) continue
            // Must contain digit
            if (!(tok ==~ /.*\d.*/)) continue
            // Must contain either / or - OR be primarily digits (like 0042)
            if (tok.contains("/") || tok.matches(/.*-\d.*/) || tok ==~ /\d{3,}/) return tok
        }
        return null
    }

    // ── Invoice date ─────────────────────────────────────────────────────────

    static LocalDate findInvoiceDate(List<String> lines) {
        def labelRe = ~/(?i)(invoice\s*date|bill\s*date|dated?|date\s*of\s*(?:invoice|bill))/
        for (int i = 0; i < lines.size(); i++) {
            def line = lines[i]
            def m = labelRe.matcher(line)
            if (!m.find() || OTHER_DATE.matcher(line).find()) continue
            def rest = line.substring(m.end()).replaceFirst(/^[\s:.]+/, "").trim()
            def d = pickDate(rest)
            if (d) return d
            for (int j = 1; j <= 3 && i + j < lines.size(); j++) {
                d = OTHER_DATE.matcher(lines[i + j]).find() ? null : pickDate(lines[i + j])
                if (d) return d
            }
        }
        // Fallback: any date-shaped token in first ~30 lines
        for (int i = 0; i < Math.min(lines.size(), 30); i++) {
            def d = OTHER_DATE.matcher(lines[i]).find() ? null : pickDate(lines[i])
            if (d) return d
        }
        return null
    }

    private static LocalDate pickDate(String s) {
        def m = DATE_CANDIDATE.matcher(s ?: "")
        while (m.find()) {
            String year = m.group(1) ?: m.group(7) ?: m.group(10) ?: m.group(13), month = m.group(2) ?: m.group(6) ?: m.group(9) ?: m.group(11), day = m.group(3) ?: m.group(4) ?: m.group(8) ?: m.group(12)
            int at = month.isInteger() ? month as int : MONTHS.findIndexOf { it.startsWith(month.toLowerCase()) } + 1
            try {
                return LocalDate.of((year.length() == 2 ? "20" + year : year) as int, at, day as int)
            } catch (java.time.DateTimeException ignored) {}      // not a date, like 12-26-27
        }
        return null
    }

    // ── Grand total ──────────────────────────────────────────────────────────

    /** Pick the strongest total: prefer explicit labels ("Amount Payable" / "Grand Total") over generic "Total". */
    static BigDecimal findGrandTotal(List<String> lines) {
        BigDecimal best = null
        def priority = { String lbl ->
            def l = lbl.toLowerCase()
            if (l.contains("amount payable")) return 100
            if (l.contains("net payable")) return 90
            if (l.contains("grand total")) return 80
            if (l.contains("invoice total")) return 70
            if (l.contains("amount chargeable")) return 65
            if (l.contains("net amount")) return 60
            if (l.contains("total amount")) return 50
            if (l.contains("total value") || l.contains("total invoice value")) return 45
            // Plain "total" alone — lowest, only picked when nothing better matched.
            return 10
        }
        int bestPriority = -1
        for (int i = 0; i < lines.size(); i++) {
            def line = lines[i]
            def lm = GRAND_TOTAL_LABEL.matcher(line)
            if (!lm.find()) continue
            if (MONEY_PAID.matcher(line.substring(0, lm.end()) + line.substring(lm.end()).split(/\d/, 2)[0]).find()) continue      // "Total amount paid" is not what the bill comes to
            def lbl = lm.group(1)
            def p = priority(lbl)
            // Total lines can flatten column-wise: pick the LARGEST amount on the label line
            // (qty like "34,930.000" won't beat "52,44,740.00"), fall back to next line.
            def amt = largestAmount(line.substring(lm.end()))
            // a heading ("Qty  Rate  Net Amount") has no total below it
            if (amt == null && i + 1 < lines.size() && line.trim().split(/\s{2,}/).size() <= 2 && !(lines[i + 1] =~ /(?i)[a-z]{4}/)) amt = largestAmount(lines[i + 1])
            if (amt == null) amt = line.substring(lm.end()).findAll(/(?<![\w.,%])\d[\d,]*(?![\w.%])/).collect { new BigDecimal(it.replace(",", "")) }.max()      // a bill without paise
            if (amt != null && (p > bestPriority || (p == bestPriority && amt > (best ?: 0.0G)))) {
                best = amt
                bestPriority = p
            }
        }
        return best
    }

    private static BigDecimal largestAmount(String s) {
        if (!s) return null
        def amounts = BillLineItems.extractAllAmounts(s)
        return amounts.isEmpty() ? null : amounts.max()
    }

    // ── Fuzzy name matching ──────────────────────────────────────────────────

    /** Normalize a name for comparison: lowercase, collapse whitespace, handle abbreviations. */
    /** NEW7 split: delegates to {@link com.trading.app.util.BillNameMatcher}. */
    static boolean fuzzyNameMatch(String extracted, String expected) {
        com.trading.app.util.BillNameMatcher.fuzzyNameMatch(extracted, expected)
    }
}
