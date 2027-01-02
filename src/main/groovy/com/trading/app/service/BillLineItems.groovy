package com.trading.app.service

import com.trading.app.dto.BillDraftDTO.LineDraft

import java.util.regex.Pattern

/** The product rows of a bill's text, for {@link BillTextParser}. */
class BillLineItems {

    // Amount: allow with or without ₹, Indian comma grouping, always ends in .dd
    private static final Pattern AMOUNT =
        ~/(?:₹|Rs\.?)?\s*([\d]{1,3}(?:,\d{2,3})*\.\d{2}|\d+\.\d{2})/
    // HSN: standalone 4/6/8 digit code
    private static final Pattern HSN = ~/\b(\d{4}|\d{6}|\d{8})\b/
    // Unit tokens after a numeric qty
    private static final Pattern QTY_WITH_UNIT =
        ~/(?i)\b(\d+(?:\.\d+)?)\s*(TIN|TINS|KG|KGS|GM|GMS|GRAM|GRAMS|LTR|LTRS|LITRE|LITRES|LITER|LITERS|ML|PCS|PIECE|PIECES|BOX|BOXES|NOS|NO|UNIT|UNITS|PACK|PACKS|BAGS?|SET|SETS|DOZ|DOZEN|CTN|CARTON|CRT|BOTTLE|BOTTLES|PC|MTR|METER|METERS|FT|BUNDLE|BUNDLES)\b/
    // GST rate on line item: "(18%)" or "18%"
    private static final Pattern GST_RATE_ON_LINE = ~/\(?(\d{1,2}(?:\.\d+)?)\s*%\)?/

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
                    && !BillTextParser.looksLikeLabel(next)) {
                    if (next ==~ /^[A-Za-z][A-Za-z0-9\s,.\-()\/]{1,50}$/) {
                        descriptionLine = next
                    }
                }
            }

            // GST rate from the line if present ("(18%)" or bare "18%")
            List<BigDecimal> rates = []
            def gm = GST_RATE_ON_LINE.matcher(line)
            while (gm.find()) {
                def r = new BigDecimal(gm.group(1))
                if (r <= 40) rates << r  // GST rates: 0/5/12/18/28
            }
            BigDecimal gstRate = gstRateOf(rates)

            def key = "${hsn}|${productName}|${qty}|${amount}".toString()
            if (seenKeys.add(key)) {
                out << new LineDraft(
                    hsn: hsn,
                    rawName: productName.take(255),
                    description: descriptionLine?.take(255),
                    quantity: qty,
                    rate: rate,
                    amount: amount,
                    taxable: taxableOf(amounts, gstRate),
                    gstRate: gstRate
                )
            }
        }
        return out
    }

    private static final List<BigDecimal> HALF_RATES = [1.5G, 2.5G, 6.0G, 9.0G, 14.0G, 20.0G]     // CGST or SGST alone; the full rates are 3, 5, 12, 18, 28, 40

    /** The first rate on the line; CGST and SGST printed side by side count together. */
    private static BigDecimal gstRateOf(List<BigDecimal> rates) {
        List<BigDecimal> charged = rates.findAll { it > 0.0G } ?: rates
        if (!charged) return null
        boolean halves = charged.size() > 1 && charged[0].compareTo(charged[1]) == 0 && HALF_RATES.any { it.compareTo(charged[0]) == 0 }
        return halves ? charged[0] * 2.0G : charged[0]
    }

    /** The amount that, with the GST after it or at this rate, gives the line total; the line total itself if there is none. */
    private static BigDecimal taxableOf(List<BigDecimal> amounts, BigDecimal gstRate) {
        BigDecimal total = amounts[-1]
        for (int i = 1; i < amounts.size() - 1; i++) {
            BigDecimal tax = (amounts.subList(i + 1, amounts.size() - 1).sum() ?: 0.0G) as BigDecimal
            BigDecimal atRate = amounts[i] * (gstRate ?: 0.0G) / 100.0G
            if ([tax, atRate].any { it > 0.0G && (amounts[i] + it - total).abs() <= 1.0G }) return amounts[i]
        }
        return total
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

    static List<BigDecimal> extractAllAmounts(String s) {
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
}
