package com.trading.app.service

import com.trading.app.exception.ValidationException
import org.apache.commons.csv.CSVFormat
import org.apache.commons.csv.CSVParser
import org.springframework.stereotype.Service
import java.time.DateTimeException
import java.time.LocalDate

/** One line of a bank statement. The amount is above zero; moneyIn is null when the file does not tell the direction. */
class BankStatementRecord { LocalDate date; String description; BigDecimal amount; Boolean moneyIn }

/**
 * Reads the CSV file of a bank statement. Banks name and order the columns as they like and print lines above and below
 * the list, so the heading is looked for, and only rows with a date and an amount count.
 */
@Service
class BankStatementParser {

    private static final List<String> MONTHS = ["jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec"]
    // Whole words only: a column "Type" may also say Cheque, Cash or Card, which tells no direction.
    private static final Set<String> IN = ["c", "cr", "credit", "deposit", "dep"] as Set, OUT = ["d", "dr", "debit", "withdrawal", "wdl"] as Set
    private static final String NEEDED = "The file needs a heading with the columns date, description and amount, or date, description, withdrawal and deposit."

    /** @return lines: the records; leftOut: rows below the heading with a figure but without a usable date and amount, such as "Closing balance" */
    Map<String, List> parse(String csv) {
        String text = csv.replace("\uFEFF", "")
        char comma = [(',' as char), (';' as char), ('\t' as char)].max { char c -> text.count(c as String) }
        List<List<String>> rows
        try {
            rows = CSVParser.parse(text, CSVFormat.DEFAULT.withDelimiter(comma)).collect { record -> record.collect { (it ?: "").trim() } as List<String> }
        } catch (IOException | IllegalStateException | UncheckedIOException e) {
            throw new ValidationException("This is not a valid CSV file.", e)
        }
        Map<String, Integer> at = null
        int first = rows.take(60).findIndexOf { at = columnsOf(it); at != null }
        if (first < 0) throw new ValidationException("No bank statement was found in this file. ${NEEDED}")

        List<BankStatementRecord> lines = []
        List<String> leftOut = []
        boolean signs = false            // one minus in the column of amounts: then the others are money in
        // A comma inside a text without quotes moves all that follows one column on: no figure of a row with more cells than
        // the heading can be trusted, unless most rows end with an empty one.
        int width = rows[first].findLastIndexOf { it } + 1, cells = rows[first].size()
        List<List<String>> below = rows.drop(first + 1)
        def usual = below.countBy { it.size() }.max { it.value }
        if (usual && usual.value > 2 && usual.value * 2 > below.size()) cells = Math.max(cells, usual.key)
        Closure shifted = { List<String> row -> row.size() > cells || row.drop(width).any() }
        below.each { List<String> row ->
            Closure cell = { String name -> at[name] == null ? "" : row[at[name]] ?: "" }
            LocalDate date = dateOf(cell("date"))
            if (date == null && monthFirst(cell("date"))) throw new ValidationException("The dates of this file stand month first (${cell("date")}). Save it with the day first, like 30/04/2026.")
            BigDecimal out = amountOf(cell("out")), into = amountOf(cell("in")), one = amountOf(cell("amount"))
            BigDecimal amount = [out, into, one].find { it }
            if (date == null || amount == null || shifted(row)) {
                if (row.any { it =~ /\d/ }) leftOut << row.findAll().join(" ").take(60)
                return
            }
            if (!out && !into && amount < 0) signs = true
            String side = (cell("side") ?: cell("amount").replaceFirst(/(?i)^\W*(?:rs|inr)/, "")).replaceAll(/[^A-Za-z]/, "").toLowerCase()
            Boolean moneyIn = out ? false : into ? true : amount < 0 ? false : side in IN ? true : side in OUT ? false : null
            lines << new BankStatementRecord(date: date, description: cell("text").replaceAll(/\s+/, " ").take(500), amount: amount.abs(), moneyIn: moneyIn)
        }
        if (lines.isEmpty() && below.any { shifted(it) && dateOf(it[at.date] ?: "") }) throw new ValidationException("The rows of this file have more cells than its heading. A text with a comma in it needs quotes; open the file in a spreadsheet and save it as CSV again.")
        if (lines.isEmpty()) throw new ValidationException("No line with a date (like 30-04-2026) and an amount was found. ${NEEDED}")
        if (signs) lines.findAll { it.moneyIn == null }.each { it.moneyIn = true }
        return [lines: lines, leftOut: leftOut]
    }

    /** Where each column stands, or null when the row is no heading. */
    private static Map<String, Integer> columnsOf(List<String> row) {
        List<String> heads = row.collect { it.toLowerCase().replaceAll(/[^a-z]+/, " ").trim() }
        Closure find = { String pattern -> int i = heads.findIndexOf { it =~ pattern }; i < 0 ? null : i }
        int amount = heads.findIndexOf { it ==~ /(?:(?:transaction|txn|tran) )?(?:amount|amt)(?: (?:in )?(?:inr|rs))?/ }
        Map<String, Integer> at = [
            date: find(/^(?!value).*\b(?:date|dt)\b/) ?: find(/\b(?:date|dt)\b/), text: find(/description|narration|particular|remark|detail/),
            out: find(/withdraw|^debits?\b(?! (?:credit|card))|^dr\b(?! cr)/), in: find(/deposit|^credits?\b(?! (?:debit|card))|^cr\b(?! dr)/), amount: amount < 0 ? null : amount]
        // Beside the amount. One farther on is that of the balance.
        if (amount >= 0) at.side = [/dr cr|cr dr|debit credit|credit debit/, /(?:transaction |txn )?type/].findResult { String name -> [amount - 1, amount + 1].find { it >= 0 && heads[it] ==~ name } }
        return at.date != null && (at.amount != null || at.out != null && at.in != null) ? at : null
    }

    /** 2026-04-30, 30/04/2026, 30-04-26, 30 Apr 2026; the day stands first, as in India. */
    private static LocalDate dateOf(String text) {
        def year = text =~ /^(\d{4})[-\/.](\d{1,2})[-\/.](\d{1,2})\b/, day = text =~ /^(\d{1,2})[-\/. ]+(\d{1,2}|[A-Za-z]{3,9})[-\/., ]+(\d{4}|\d{2})\b/
        List<String> ymd = year.find() ? [year.group(1), year.group(2), year.group(3)] : day.find() ? [day.group(3), day.group(2), day.group(1)] : null
        if (ymd == null) return null
        int month = ymd[1].isInteger() ? ymd[1] as int : MONTHS.indexOf(ymd[1].toLowerCase().take(3)) + 1
        try {
            return LocalDate.of((ymd[0] as int) + (ymd[0].length() == 2 ? 2000 : 0), month, ymd[2] as int)
        } catch (DateTimeException ignored) {
            return null
        }
    }

    private static boolean monthFirst(String text) {
        def m = text =~ /^(\d{1,2})[-\/.](\d{1,2})[-\/.]\d{2,4}\b/
        return m.find() && (m.group(1) as int) in 1..12 && (m.group(2) as int) in 13..31
    }

    /** "1,20,000.50", "₹ 500 Cr", "(500.00)", "-500"; null for an empty cell, a dash or a word. */
    private static BigDecimal amountOf(String text) {
        def m = text.replaceAll(/[\u2212\u2013\u2014]/, "-") =~ /^\W*?([-(]?)\s*(?i:rs\.?|inr|₹)?\s*(-?)(\d[\d,]*(?:\.\d+)?|\.\d+)\s*\)?\s*(?i:cr|dr)?\.?$/
        if (!m.find()) return null
        BigDecimal n = new BigDecimal(m.group(3).replace(",", "")).setScale(2, java.math.RoundingMode.HALF_UP)
        return m.group(1) || m.group(2) ? n.negate() : n
    }
}
