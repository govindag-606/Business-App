package com.trading.app.controller

import com.trading.app.exception.ValidationException
import com.trading.app.service.LedgerReportService
import com.trading.app.service.ReportService
import com.trading.app.util.CsvEscaper
import com.trading.app.util.InputValidator
import com.trading.app.util.LedgerCsvExporter
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.*

import java.time.LocalDate

@Controller
class DailyLedgerController {

    private final ReportService reportService
    private final InputValidator inputValidator
    private final LedgerReportService ledgerReportService

    DailyLedgerController(ReportService reportService, InputValidator inputValidator,
                          LedgerReportService ledgerReportService) {
        this.reportService = reportService
        this.ledgerReportService = ledgerReportService
        this.inputValidator = inputValidator
    }

    @GetMapping("/daily-ledger")
    String dailyLedger(@RequestParam(name = "fromDate", required = false) String fromDate,
                       @RequestParam(name = "toDate", required = false) String toDate,
                       Model model) {
        LocalDate from = fromDate ? inputValidator.validateLocalDate(fromDate) : LocalDate.now()
        LocalDate to   = toDate   ? inputValidator.validateLocalDate(toDate)   : LocalDate.now()
        if (from.isAfter(to)) {
            throw new ValidationException("From date cannot be after To date")
        }
        model.addAttribute("ledger", reportService.getDailyLedger(from, to))
        model.addAttribute("cashBook", ledgerReportService.getCashBook(from, to))
        return "daily-ledger"
    }

    @GetMapping("/daily-ledger/export")
    @PreAuthorize("hasAuthority('CAP_EXPORT')")
    ResponseEntity<byte[]> exportDailyLedger(@RequestParam(name = "fromDate", required = false) String fromDate,
                                             @RequestParam(name = "toDate", required = false) String toDate) {
        LocalDate from = fromDate ? inputValidator.validateLocalDate(fromDate) : LocalDate.now()
        LocalDate to   = toDate   ? inputValidator.validateLocalDate(toDate)   : LocalDate.now()
        if (from.isAfter(to)) {
            throw new ValidationException("From date cannot be after To date")
        }
        return CsvEscaper.download("ledger-${from}-to-${to}.csv", LedgerCsvExporter.buildLedgerCsv(reportService.getDailyLedger(from, to)))
    }
}
