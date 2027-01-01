package com.trading.app.util

import org.springframework.http.HttpHeaders
import org.springframework.http.ResponseEntity

import java.nio.charset.StandardCharsets

// RFC 4180 CSV field quoting. Pure static utility — no Spring bean needed.
// Used by export endpoints that emit CSV via StringBuilder concatenation,
// where party/product names may contain commas, quotes, or newlines.
class CsvEscaper {

    // Excel reads UTF-8 (₹, Hindi names) correctly only when the file starts with this mark.
    private static final String UTF8_BOM = "\uFEFF"

    /**
     * RFC 4180 CSV field quoting: if the field contains comma, quote, CR or LF,
     * wrap in double-quotes and double any embedded quotes. Otherwise return as-is.
     */
    static String escape(Object value) {
        if (value == null) return ""
        String s = value.toString()
        // A name such as "=HYPERLINK(...)" would run as a formula in Excel; a leading quote keeps it text.
        if (value instanceof CharSequence && s ==~ /(?s)[=+\-@\t\r].*/) s = "'" + s
        if (s.indexOf(',') < 0 && s.indexOf('"') < 0 && s.indexOf('\n') < 0 && s.indexOf('\r') < 0) {
            return s
        }
        return '"' + s.replace('"', '""') + '"'
    }

    static String row(Object... values) {
        return values.collect { escape(it) }.join(',') + '\n'
    }

    /** CSV file download; fileName must be built from validated values only. */
    static ResponseEntity<byte[]> download(String fileName, String csv) {
        ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"${fileName}\"" as String)
            .header(HttpHeaders.CONTENT_TYPE, "text/csv;charset=UTF-8")
            .body((UTF8_BOM + csv).getBytes(StandardCharsets.UTF_8))
    }

    static void main(String[] args) {
        assert escape("hello") == "hello"
        assert escape("Acme, Inc.") == '"Acme, Inc."'
        assert escape('Joe "Big" Smith') == '"Joe ""Big"" Smith"'
        assert escape(null) == ""
        assert escape("=1+1") == "'=1+1"
        assert escape(-5.00G) == "-5.00"
        println "CsvEscaper OK"
    }
}
