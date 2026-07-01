package com.trading.app.util

class LedgerCsvExporter {
    static String buildLedgerCsv(Map ledger) {
        StringBuilder sb = new StringBuilder()
        sb.append(CsvEscaper.row("Type", "Date", "Party", "Product", "Quantity", "Amount"))

        ledger.purchases?.each { p ->
            sb.append(CsvEscaper.row("PURCHASE", p.transactionDate, p.party?.name, p.product?.name, p.quantity, p.amount))
        }

        ledger.sales?.each { s ->
            sb.append(CsvEscaper.row("SALE", s.transactionDate, s.party?.name, s.product?.name, s.quantity, s.amount))
        }

        return sb.toString()
    }
}
