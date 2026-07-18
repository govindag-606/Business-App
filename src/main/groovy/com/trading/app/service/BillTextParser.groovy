package com.trading.app.service

import com.trading.app.dto.BillDraftDTO
import com.trading.app.dto.BillDraftDTO.LineDraft
import com.trading.app.entity.ledger.TransactionType

import java.time.LocalDate
import java.time.format.DateTimeFormatter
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
    // Date formats (order matters — try longer first)
    private static final List<String> DATE_FORMATS = [
        "dd MMM yyyy", "dd MMMM yyyy", "d MMM yyyy", "d MMMM yyyy",
        "dd/MM/yyyy", "dd-MM-yyyy", "d/M/yyyy", "d-M-yyyy",
        "dd/MM/yy", "dd-MM-yy", "yyyy-MM-dd"
    ]
    // A date-shaped substring: 05 Jul 2026 / 05-07-2026 / 05/07/26 / 2026-07-05
    private static final Pattern DATE_CANDIDATE =
        ~/(\d{1,2}[\s\/\-][A-Za-z]{3,9}[\s\/\-]\d{2,4}|\d{1,2}[\/\-]\d{1,2}[\/\-]\d{2,4}|\d{4}-\d{2}-\d{2})/
    // Amount: allow with or without ₹, Indian comma grouping, always ends in .dd
    private static final Pattern AMOUNT =
        ~/(?:₹|Rs\.?)?\s*([\d]{1,3}(?:,\d{2,3})*\.\d{2}|\d+\.\d{2})/
    // Grand total keyword variants (case-insensitive). Multi-line safe: value can be on next line.
    private static final Pattern GRAND_TOTAL_LABEL =
        ~/(?i)(grand\s*total|amount\s*payable|net\s*payable|net\s*amount|invoice\s*total|total\s*amount(?!\s*\(in\s*words))/
    // HSN: standalone 4/6/8 digit code
    private static final Pattern HSN = ~/\b(\d{4}|\d{6}|\d{8})\b/
    // Unit tokens after a numeric qty
    private static final Pattern QTY_WITH_UNIT =
        ~/(?i)\b(\d+(?:\.\d+)?)\s*(TIN|TINS|KG|KGS|GM|GMS|GRAM|GRAMS|LTR|LTRS|LITRE|LITRES|LITER|LITERS|ML|PCS|PIECE|PIECES|BOX|BOXES|NOS|NO|UNIT|UNITS|PACK|PACKS|BAGS?|SET|SETS|DOZ|DOZEN|CTN|CARTON|CRT|BOTTLE|BOTTLES|PC|MTR|METER|METERS|FT|BUNDLE|BUNDLES)\b/
    private static final Pattern PHONE = ~/(?:\+?91[\s\-]?)?[6-9]\d{9}/
    // GST rate on line item: "(18%)" or "18%"
    private static final Pattern GST_RATE_ON_LINE = ~/\(?(\d{1,2}(?:\.\d+)?)\s*%\)?/

    // ── Main entry ───────────────────────────────────────────────────────────

    /**
     * Parse extracted text into a partial draft. Direction / party / lines / totals populated.
     * partyId, matchedProductName etc. left null — service fills those from DB matching.
     */
    static BillDraftDTO parse(String rawText, String firmGstin) {
        def draft = new BillDraftDTO(
            draftId: UUID.randomUUID().toString(),
            rawText: rawText,
            warnings: [] as List<String>,
            lines: [] as List<LineDraft>
        )
        def lines = rawText.split(/\r?\n/) as List<String>

        def gstins = findAllGstins(rawText)
        detectDirection(draft, gstins, firmGstin, rawText)
        extractParty(draft, gstins, firmGstin, lines)
        extractFirmName(draft, lines)
        draft.invoiceNumber = findInvoiceNumber(lines)
        draft.invoiceDate = findInvoiceDate(lines)
        draft.billTotal = findGrandTotal(lines) ?: 0.0G
        draft.lines = extractLineItems(lines)
        return draft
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
                "Either the bill is for a different firm, or your Firm Settings GSTIN is wrong.")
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

        // Look for the customer-side label; take first non-noise line after it.
        String name = findValueNearLabel(lines,
            [~/(?i)^\s*(customer\s*details|bill\s*to|buyer|billed\s*to|consignee|to)\s*[:.]?\s*$/,
             ~/(?i)(customer\s*details|bill\s*to|buyer|billed\s*to|consignee)\s*[:.]/],
            5)
        if (name) draft.partyName = name.take(255)
        // Fallback for B2B with GSTIN: line above the party GSTIN
        if (!draft.partyName && partyGstin) {
            draft.partyName = findNameNearGstin(lines.join("\n"), partyGstin)?.take(255)
        }
    }

    /** Extract firm name (seller side) from the bill. Looks for company name patterns or labels like "From:", "Seller:". */
    static void extractFirmName(BillDraftDTO draft, List<String> lines) {
        // Try labeled extraction first (From, Seller, Bill From, etc.)
        String name = findValueNearLabel(lines,
            [~/(?i)^\s*(from|bill\s*from|seller)\s*[:.]?\s*$/,
             ~/(?i)(from|bill\s*from|seller)\s*[:.]/],
            5)

        if (!name) {
            // Fallback: look for company name at the top of the bill (often appears with M/S prefix)
            for (int i = 0; i < Math.min(lines.size(), 10); i++) {
                def line = lines[i].trim()
                if (line.toUpperCase().startsWith("M/S ") || line.toUpperCase().startsWith("MS ")) {
                    name = line.replaceFirst(/^(M\/S|MS)\s+/i, "").trim()
                    if (name && name.length() > 3 && !name.matches(/.*\d{2}[A-Z]{5}\d{4}[A-Z][1-9A-Z]Z[0-9A-Z].*/)) {
                        break
                    }
                } else if (line.toUpperCase().contains("TRADERS") || line.toUpperCase().contains("LIMITED") ||
                          line.toUpperCase().contains("PRIVATE") || line.toUpperCase().contains("COMPANY")) {
                    // Look for company-name keywords
                    if (line.matches(/^[A-Za-z\s.,&'-]+(?:TRADERS|LIMITED|LTD|PRIVATE|COMPANY|PVT|INC|LLC|LLP).*$/i)) {
                        name = line
                        break
                    }
                }
            }
        }

        if (name) {
            draft.firmNameExtracted = name.take(255)
        }
    }

    /** Find value on same line as label OR on subsequent lines (skipping other labels). */
    private static String findValueNearLabel(List<String> lines,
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
    private static boolean looksLikeLabel(String s) {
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

    private static String findNameNearGstin(String text, String gstin) {
        if (!gstin) return null
        def lines = text.split(/\r?\n/)
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].contains(gstin)) {
                for (int j = i - 1; j >= Math.max(0, i - 5); j--) {
                    def s = lines[j].trim()
                    if (s && !s.matches(/^[\d\s\W]+$/) && s.length() >= 3) return s
                }
                return null
            }
        }
        return null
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
            if (!m.find()) continue
            def rest = line.substring(m.end()).replaceFirst(/^[\s:.]+/, "").trim()
            def d = pickDate(rest)
            if (d) return d
            for (int j = 1; j <= 3 && i + j < lines.size(); j++) {
                d = pickDate(lines[i + j])
                if (d) return d
            }
        }
        // Fallback: any date-shaped token in first ~30 lines
        for (int i = 0; i < Math.min(lines.size(), 30); i++) {
            def d = pickDate(lines[i])
            if (d) return d
        }
        return null
    }

    private static LocalDate pickDate(String s) {
        if (!s) return null
        def m = DATE_CANDIDATE.matcher(s)
        while (m.find()) {
            def cand = m.group(1)
            for (String fmt : DATE_FORMATS) {
                try {
                    return LocalDate.parse(cand, DateTimeFormatter.ofPattern(fmt, Locale.ENGLISH))
                } catch (Exception ignored) {}
            }
        }
        return null
    }

    // ── Grand total ──────────────────────────────────────────────────────────

    /** Pick the strongest total: prefer "Amount Payable" / "Grand Total" LAST occurrence. */
    static BigDecimal findGrandTotal(List<String> lines) {
        BigDecimal best = null
        def priority = { String lbl ->
            def l = lbl.toLowerCase()
            if (l.contains("amount payable")) return 100
            if (l.contains("net payable")) return 90
            if (l.contains("grand total")) return 80
            if (l.contains("invoice total")) return 70
            if (l.contains("net amount")) return 60
            if (l.contains("total amount")) return 50
            return 0
        }
        int bestPriority = -1
        for (int i = 0; i < lines.size(); i++) {
            def line = lines[i]
            def lm = GRAND_TOTAL_LABEL.matcher(line)
            if (!lm.find()) continue
            def lbl = lm.group(1)
            def p = priority(lbl)
            // Search same line + next 1 for amount
            def amt = firstAmount(line.substring(lm.end())) ?: (i + 1 < lines.size() ? firstAmount(lines[i + 1]) : null)
            if (amt != null && (p > bestPriority || (p == bestPriority && amt > (best ?: 0.0G)))) {
                best = amt
                bestPriority = p
            }
        }
        return best
    }

    private static BigDecimal firstAmount(String s) {
        if (!s) return null
        def m = AMOUNT.matcher(s)
        if (m.find()) {
            try { return new BigDecimal(m.group(1).replace(",", "")) } catch (Exception ignored) {}
        }
        return null
    }

    // ── Line items ───────────────────────────────────────────────────────────

    /**
     * Extract line items. Requires: HSN + at least one amount + (optional) qty-with-unit.
     * Strategy: find each unique HSN row, parse qty via unit-token, rate as first amount,
     * line-total as last amount. Skip the tax-summary table rows (short numeric rows).
     */
    static List<LineDraft> extractLineItems(List<String> lines) {
        def out = [] as List<LineDraft>
        def seenKeys = [] as Set  // dedupe across multi-page bills

        for (int i = 0; i < lines.size(); i++) {
            def line = lines[i]
            String hsn = firstHsn(line)
            if (!hsn) continue

            // A real product line has a description BEFORE the HSN (product name).
            // Tax-summary rows have HSN at the start (or only a serial number before it).
            def beforeHsn = line.substring(0, line.indexOf(hsn))
                                .replaceFirst(/^\s*\d+\s*[.)\-]?\s*/, "")  // strip leading serial num
                                .trim()
            if (beforeHsn.replaceAll(/[^A-Za-z]/, "").length() < 3) continue  // no description → summary row

            def amounts = extractAllAmounts(line)
            if (amounts.isEmpty()) continue

            // qty via unit token
            BigDecimal qty = null
            String unit = null
            def qm = QTY_WITH_UNIT.matcher(line)
            if (qm.find()) {
                try { qty = new BigDecimal(qm.group(1)) } catch (Exception ignored) {}
                unit = qm.group(2)?.toUpperCase()
            }
            // fallback: if no unit token, and there are ≥3 amounts, treat second-to-last as amount, first as rate
            if (qty == null && amounts.size() >= 2) {
                // Pick a numeric token from line that isn't in `amounts` (i.e. an int)
                def intTokens = line.findAll(/\b(\d+)\b/).collect { it as Integer }
                def hsnAsInt = hsn as Integer
                def candidate = intTokens.find { it != hsnAsInt && it > 0 && it < 1_000_000 && !(it in [1,2,3,4,5,6,7,8,9] && amounts.size() > 3) }
                if (candidate != null) qty = candidate as BigDecimal
            }

            BigDecimal rate = amounts[0]  // first decimal amount ≈ rate/item
            BigDecimal amount = amounts[-1]  // last decimal amount ≈ line total

            // Sanity: if qty * rate ≈ amount, great. If not and we have taxable + tax + total pattern,
            //         then amount[0]=rate, amount[1]=taxable, amount[2]=tax, amount[3]=total.
            if (qty != null && amounts.size() >= 4) {
                def taxable = amounts[amounts.size() - 3]
                def maybeRate = amounts[0]
                if ((qty * maybeRate - taxable).abs() < 1.0G) {
                    rate = maybeRate
                    amount = amounts[-1]
                }
            }

            String productName = extractDescription(line, hsn)
            // Continuation line (product notes / description in a smaller font on real bills).
            // Keep it SEPARATE from productName — different semantics.
            String descriptionLine = null
            if (i + 1 < lines.size()) {
                def next = lines[i + 1].trim()
                if (next && !firstHsn(next) && !AMOUNT.matcher(next).find() && next.length() < 60
                    && !looksLikeLabel(next)) {
                    if (next ==~ /^[A-Za-z][A-Za-z0-9\s,.\-()\/]{1,50}$/) {
                        descriptionLine = next
                    }
                }
            }

            // GST rate from the line if present ("(18%)" or bare "18%")
            BigDecimal gstRate = null
            def gm = GST_RATE_ON_LINE.matcher(line)
            while (gm.find()) {
                try {
                    def r = new BigDecimal(gm.group(1))
                    if (r >= 0 && r <= 40) { gstRate = r; break }  // GST rates: 0/5/12/18/28
                } catch (Exception ignored) {}
            }

            def key = "${hsn}|${productName}|${qty}|${amount}".toString()
            if (seenKeys.add(key)) {
                out << new LineDraft(
                    hsn: hsn,
                    rawName: productName.take(255),
                    description: descriptionLine?.take(255),
                    quantity: qty,
                    rate: rate,
                    amount: amount,
                    gstRate: gstRate
                )
            }
        }
        return out
    }

    private static String firstHsn(String line) {
        def m = HSN.matcher(line)
        while (m.find()) {
            def cand = m.group(1)
            def n = cand as Long
            // Year filter — 4-digit years aren't HSNs
            if (cand.length() == 4 && n >= 1900 && n <= 2100) continue
            // Not part of a currency amount / grouped number (e.g. 2700 in 2700.00, or 350 in 1,350)
            int start = m.start()
            int end = m.end()
            if (start > 0) {
                char prev = line.charAt(start - 1)
                if (prev == '.' || prev == ',') continue
            }
            if (end < line.length()) {
                char next = line.charAt(end)
                if (next == '.' || next == ',') continue
            }
            return cand
        }
        return null
    }

    private static List<BigDecimal> extractAllAmounts(String s) {
        def out = []
        def m = AMOUNT.matcher(s)
        while (m.find()) {
            try { out << new BigDecimal(m.group(1).replace(",", "")) } catch (Exception ignored) {}
        }
        return out
    }

    private static String extractDescription(String line, String hsn) {
        // Description = text between (optional S.No) and HSN
        int hsnPos = line.indexOf(hsn)
        if (hsnPos < 0) return line.take(60)
        def before = line.substring(0, hsnPos).trim()
        // Strip leading serial number "1 ", "01. " etc.
        before = before.replaceFirst(/^\d+\s*[.)\-]?\s*/, "")
        // Collapse whitespace
        return before.replaceAll(/\s{2,}/, " ").trim()
    }

    // ── Fuzzy name matching ──────────────────────────────────────────────────

    /** Normalize a name for comparison: lowercase, collapse whitespace, handle abbreviations. */
    private static String normalizeName(String s) {
        if (!s) return ""
        def normalized = s.toLowerCase()
            .replaceAll(/\s+/, " ")
            .trim()
        // Handle common abbreviations
        normalized = normalized
            .replaceAll(/(private\s+limited|pvt\.?\s*ltd\.?)/, "pvt ltd")
            .replaceAll(/(limited\s+liability\s+company|llc)/, "llc")
            .replaceAll(/\b(shri|shree|shrim|sh)\b/, "shri")
            .replaceAll(/\b(shrimati|smt|ms)\b/, "smt")
            .replaceAll(/\b(and|&)\b/, "and")
            .replaceAll(/[,.]/, "")
        return normalized.replaceAll(/\s+/, " ").trim()
    }

    /** Levenshtein distance between two strings. */
    private static int levenshteinDistance(String a, String b) {
        if (!a) return b?.length() ?: 0
        if (!b) return a?.length() ?: 0
        int[][] dp = new int[a.length() + 1][b.length() + 1]
        for (int i = 0; i <= a.length(); i++) dp[i][0] = i
        for (int j = 0; j <= b.length(); j++) dp[0][j] = j
        for (int i = 1; i <= a.length(); i++) {
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1
                dp[i][j] = Math.min(
                    Math.min(dp[i - 1][j] + 1, dp[i][j - 1] + 1),
                    dp[i - 1][j - 1] + cost
                )
            }
        }
        return dp[a.length()][b.length()]
    }

    /** Check if two names match with fuzzy tolerance (≤2 char edits or 95%+ similarity). */
    static boolean fuzzyNameMatch(String extracted, String expected) {
        if (!extracted || !expected) return false
        def ex = normalizeName(extracted)
        def exp = normalizeName(expected)
        if (ex == exp) return true  // exact match after normalization
        int dist = levenshteinDistance(ex, exp)
        int maxDist = Math.max(2, Math.ceil(Math.min(ex.length(), exp.length()) * 0.05).toInteger())
        return dist <= maxDist
    }
}
