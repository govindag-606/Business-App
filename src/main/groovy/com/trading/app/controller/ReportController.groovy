package com.trading.app.controller

import com.trading.app.exception.ValidationException
import com.trading.app.service.AccountingReportService
import com.trading.app.service.LedgerReportService
import com.trading.app.service.ReportService
import com.trading.app.util.InputValidator
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam

import java.time.LocalDate

@Controller
@RequestMapping("/reports")
class ReportController {

    private static final Logger log = LoggerFactory.getLogger(ReportController.class)

    private final ReportService reportService
    private final AccountingReportService accountingReportService
    private final LedgerReportService ledgerReportService
    private final InputValidator inputValidator

    ReportController(ReportService reportService, AccountingReportService accountingReportService,
                     LedgerReportService ledgerReportService, InputValidator inputValidator) {
        this.reportService = reportService
        this.accountingReportService = accountingReportService
        this.ledgerReportService = ledgerReportService
        this.inputValidator = inputValidator
    }

    @GetMapping
    String reports(Model model,
                   @RequestParam(name = "fromDate", required = false) String fromDate,
                   @RequestParam(name = "toDate", required = false) String toDate,
                   @RequestParam(name = "period", required = false, defaultValue = "month") String period) {

        try {
            LocalDate from, to
            switch (period) {
                case "today":   from = to = LocalDate.now(); break
                case "week":    from = LocalDate.now().minusDays(7);  to = LocalDate.now(); break
                case "quarter": from = LocalDate.now().minusDays(90); to = LocalDate.now(); break
                case "custom":
                    from = fromDate ? inputValidator.validateLocalDate(fromDate) : LocalDate.now().minusDays(30)
                    to   = toDate   ? inputValidator.validateLocalDate(toDate)   : LocalDate.now()
                    if (from.isAfter(to)) {
                        throw new ValidationException("From date cannot be after To date")
                    }
                    break
                default: // month
                    from = LocalDate.now().minusDays(30); to = LocalDate.now(); period = "month"
            }

            model.addAttribute("reportData", reportService.getEnhancedReports(from, to))
            model.addAttribute("period",     period)
            model.addAttribute("fromDate",   from.toString())
            model.addAttribute("toDate",     to.toString())
            // DUAL-SYSTEM TRANSITION: legacy entity-based reports (AccountingReportService) and
            // ledger-driven reports (LedgerReportService) are rendered side-by-side on the page.
            // Legacy derives equity as A − L; ledger reads journal_line directly and lists Capital
            // and Opening Balance Equity by name. Once users confirm the ledger view matches, the
            // legacy service and its template blocks can be deleted (see @Deprecated note on
            // AccountingReportService).
            model.addAttribute("trialBalance", accountingReportService.getTrialBalance(to))
            model.addAttribute("pnl",          accountingReportService.getProfitAndLoss(from, to))
            model.addAttribute("cashFlow",     accountingReportService.getCashFlow(from, to))
            model.addAttribute("balanceSheet", accountingReportService.getBalanceSheet(to))
            model.addAttribute("ledgerBalanceSheet", ledgerReportService.getBalanceSheet(to))
            model.addAttribute("ledgerPnl",          ledgerReportService.getProfitAndLoss(from, to))
            model.addAttribute("ledgerTrialBalance", ledgerReportService.getTrialBalance(to))
        } catch (RuntimeException e) {
            log.error("Error generating report", e)
            model.addAttribute("error", e.message ?: "Unable to generate report.")
            model.addAttribute("reportData", [:])
        } catch (Exception e) {
            log.error("Unexpected error generating report", e)
            model.addAttribute("error", "An unexpected error occurred while generating the report.")
            model.addAttribute("reportData", [:])
        }
    return "reports"
    }
}
