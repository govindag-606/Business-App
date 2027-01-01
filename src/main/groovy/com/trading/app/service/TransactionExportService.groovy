package com.trading.app.service

import com.trading.app.dto.TransactionDTO
import com.trading.app.util.CsvEscaper
import org.springframework.stereotype.Service

import java.math.RoundingMode
import java.time.format.DateTimeFormatter

/** Transactions, or the payments made on them, as CSV. Taxable value and GST are separate columns for the GST return. */
@Service
class TransactionExportService {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.ENGLISH)

    String exportTransactionsAsCsv(List<TransactionDTO> transactions) {
        def sb = new StringBuilder()
        sb << CsvEscaper.row(
            "ID", "Date", "Party", "Type", "Product", "Quantity", "Unit", "Rate", "Discount", "Taxable Value", "GST Amount", "Round Off",
            "Amount", "Paid", "Due", "Payments", "Invoice#", "Vehicle#", "Remarks", "Cancelled")
        transactions.each { t ->
            sb << CsvEscaper.row(
                t.id, t.transactionDate?.format(DATE), t.partyName, t.type?.name(), t.productName,
                money(t.quantity), t.productUnit, money(t.rate), money(t.discountAmount),
                money((t.amount ?: 0.0G) - (t.gstAmount ?: 0.0G) - (t.roundOff ?: 0.0G)), money(t.gstAmount), money(t.roundOff),
                money(t.amount), money(t.paidAmount), money(t.dueAmount), t.paymentHistory?.size() ?: 0,
                t.invoiceNumber, t.vehicleNumber, t.remarks, t.cancelled ? "Yes" : "")
        }
        return sb.toString()
    }

    String exportPaymentDetailsAsCsv(List<TransactionDTO> transactions) {
        def sb = new StringBuilder()
        sb << CsvEscaper.row("TransactionID", "Date", "Party", "Product", "PaymentDate", "Amount", "Mode", "Reference", "Remarks", "Account")
        transactions.each { t ->
            t.paymentHistory?.each { p ->
                sb << CsvEscaper.row(
                    t.id, t.transactionDate?.format(DATE), t.partyName, t.productName, p.paymentDate?.format(DATE),
                    money(p.amount), p.paymentMode?.name(), p.referenceNumber, p.remarks, p.accountName)
            }
        }
        return sb.toString()
    }

    private static BigDecimal money(BigDecimal value) {
        (value ?: 0.0G).setScale(2, RoundingMode.HALF_UP)
    }
}
