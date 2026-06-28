package com.trading.app.service

import com.trading.app.dto.TransactionDTO
import com.trading.app.entity.Transaction
import org.springframework.stereotype.Service
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * Export transactions to CSV/Excel formats for reporting and accounting software integration.
 * Supports filtering and includes payment history details.
 */
@Service
class TransactionExportService {

    private static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ofPattern("dd MMM yyyy HH:mm:ss")
    private static final DateTimeFormatter DATE_ONLY = DateTimeFormatter.ofPattern("dd MMM yyyy")

    void validateDateRange(LocalDate fromDate, LocalDate toDate) {
        if (fromDate && toDate && fromDate.isAfter(toDate)) {
            throw new IllegalArgumentException("From date must be before or equal to to date")
        }
        if (toDate && toDate.isAfter(LocalDate.now())) {
            throw new IllegalArgumentException("To date cannot be in the future")
        }
    }

    /**
     * Export transactions as CSV string. Comma-separated, proper escaping for embedded commas/quotes.
     * ponytail: CSV only; Excel via Apache POI if user requests
     */
    String exportTransactionsAsCsv(List<TransactionDTO> transactions) {
        List<String> rows = []

        // Header row
        rows << [
            "ID", "Date", "Party", "Type", "Product", "Quantity", "Unit", "Rate",
            "Amount", "Paid", "Due", "Status", "Payments", "Invoice#", "Vehicle#", "Remarks"
        ].collect { escapeCsv(it) }.join(",")

        // Data rows
        transactions.each { t ->
            rows << [
                t.id,
                t.transactionDate?.format(DATE_FORMATTER) ?: "",
                escapeCsv(t.partyName),
                t.type?.name() ?: "",
                escapeCsv(t.productName),
                formatAmount(t.quantity),
                escapeCsv(t.productUnit),
                formatAmount(t.rate),
                formatAmount(t.amount),
                formatAmount(t.paidAmount),
                formatAmount(t.dueAmount),
                t.status?.name() ?: "",
                t.paymentHistory?.size() ?: 0,
                escapeCsv(t.invoiceNumber),
                escapeCsv(t.vehicleNumber),
                escapeCsv(t.remarks)
            ].collect { it == null ? "" : it.toString() }.join(",")
        }

        return rows.join("\n")
    }

    /**
     * ponytail: Lazy implementation — uses StringBuilder for one-pass generation.
     * If performance becomes issue (100k+ rows), switch to streaming iterator.
     */
    String exportPaymentDetailsAsCsv(List<TransactionDTO> transactions) {
        List<String> rows = []
        rows << "TransactionID,Date,Party,Product,PaymentDate,Amount,Mode,Reference,Remarks,Account".split(",").collect { escapeCsv(it) }.join(",")

        transactions.each { t ->
            t.paymentHistory?.each { p ->
                rows << [
                    t.id,
                    t.transactionDate?.format(DATE_FORMATTER) ?: "",
                    escapeCsv(t.partyName),
                    escapeCsv(t.productName),
                    p.paymentDate?.format(DATE_ONLY) ?: "",
                    formatAmount(p.amount),
                    p.paymentMode?.name() ?: "",
                    escapeCsv(p.referenceNumber),
                    escapeCsv(p.remarks),
                    escapeCsv(p.account?.name)
                ].collect { it == null ? "" : it.toString() }.join(",")
            }
        }

        return rows.isEmpty() ? "TransactionID,Date,Party,Product,PaymentDate,Amount,Mode,Reference,Remarks,Account" : rows.join("\n")
    }

    private static String escapeCsv(String value) {
        if (!value) return ""
        if (value.contains(",") || value.contains("\"") || value.contains("\n")) {
            return "\"${value.replace("\"", "\"\"")}\""
        }
        return value
    }

    private static String formatAmount(BigDecimal value) {
        value ? String.format("%.2f", value) : "0.00"
    }
}
