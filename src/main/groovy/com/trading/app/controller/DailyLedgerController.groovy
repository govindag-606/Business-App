package com.trading.app.controller

import com.trading.app.exception.ValidationException
import com.trading.app.service.LedgerReportService
import com.trading.app.service.ReportService
import com.trading.app.util.InputValidator
import com.trading.app.util.LedgerCsvExporter
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.*

import java.time.LocalDate

@Controller
class DailyLedgerController {

    private static final Logger log = LoggerFactory.getLogger(DailyLedgerController.class)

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

    // NOTE: this endpoint returns @ResponseBody CSV. GlobalExceptionHandler returns a
    // "redirect:" view string which would break the CSV download contract here, so we
    // keep local catches that emit a proper ResponseEntity error body.
    @GetMapping("/daily-ledger/export")
    @ResponseBody
    ResponseEntity<String> exportDailyLedger(@RequestParam(name = "fromDate", required = false) String fromDate,
                                             @RequestParam(name = "toDate", required = false) String toDate) {
        try {
            LocalDate from = fromDate ? inputValidator.validateLocalDate(fromDate) : LocalDate.now()
            LocalDate to   = toDate   ? inputValidator.validateLocalDate(toDate)   : LocalDate.now()
            if (from.isAfter(to)) {
                throw new ValidationException("From date cannot be after To date")
            }
            def ledger = reportService.getDailyLedger(from, to)
            def csv = LedgerCsvExporter.buildLedgerCsv(ledger)

            def headers = new HttpHeaders()
            headers.set("Content-Disposition", "attachment; filename=\"ledger-${from}-to-${to}.csv\"")
            headers.set("Content-Type", "text/csv")
            return ResponseEntity.ok().headers(headers).body(csv)
        } catch (RuntimeException e) {
            log.error("Error exporting daily ledger: {}", e.message)
            return ResponseEntity.badRequest().body("Could not export the ledger. Please check the dates and try again.")
        } catch (Exception e) {
            log.error("Unexpected error exporting daily ledger: ", e)
            return ResponseEntity.internalServerError().body("An unexpected error occurred while exporting the ledger.")
        }
    }
}
