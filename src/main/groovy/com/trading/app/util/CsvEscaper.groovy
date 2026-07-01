package com.trading.app.util

// RFC 4180 CSV field quoting. Pure static utility — no Spring bean needed.
// Used by export endpoints that emit CSV via StringBuilder concatenation,
// where party/product names may contain commas, quotes, or newlines.
class CsvEscaper {

    /**
     * RFC 4180 CSV field quoting: if the field contains comma, quote, CR or LF,
     * wrap in double-quotes and double any embedded quotes. Otherwise return as-is.
     */
    static String escape(Object value) {
        if (value == null) return ""
        String s = value.toString()
        if (s.indexOf(',') < 0 && s.indexOf('"') < 0 && s.indexOf('\n') < 0 && s.indexOf('\r') < 0) {
            return s
        }
        return '"' + s.replace('"', '""') + '"'
    }

    static String row(Object... values) {
        return values.collect { escape(it) }.join(',') + '\n'
    }

    static void main(String[] args) {
        assert escape("hello") == "hello"
        assert escape("Acme, Inc.") == '"Acme, Inc."'
        assert escape('Joe "Big" Smith') == '"Joe ""Big"" Smith"'
        assert escape(null) == ""
        println "CsvEscaper OK"
    }
}
