package com.trading.app.controller

import com.trading.app.service.InventoryService
import com.trading.app.service.LedgerReportService
import com.trading.app.service.StatementService
import com.trading.app.util.FinancialYears
import com.trading.app.util.InputValidator
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/** Business Summary: sales, profit, money movement, dues and stock for a period, in plain words. */
@Controller
@RequestMapping("/reports")
class ReportController {

    private final LedgerReportService ledgerReports
    private final StatementService statements
    private final InventoryService inventoryService
    private final InputValidator inputValidator

    ReportController(LedgerReportService ledgerReports, StatementService statements,
                     InventoryService inventoryService, InputValidator inputValidator) {
        this.ledgerReports = ledgerReports
        this.statements = statements
        this.inventoryService = inventoryService
        this.inputValidator = inputValidator
    }

    @GetMapping
    String reports(Model model,
                   @RequestParam(name = "fromDate", required = false) String fromDate,
                   @RequestParam(name = "toDate", required = false) String toDate,
                   @RequestParam(name = "period", required = false, defaultValue = "month") String period) {
        LocalDate today = LocalDate.now()
        LocalDate from, to = today
        switch (period) {
            case "today":   from = today; break
            case "week":    from = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)); break
            case "quarter": from = today.minusMonths(3).plusDays(1); break
            case "year":    from = FinancialYears.startOf(today); break
            case "custom":
                to   = toDate   ? inputValidator.validateLocalDate(toDate)   : today
                from = fromDate ? inputValidator.validateLocalDate(fromDate) : FinancialYears.startOf(to)
                InputValidator.validatePeriod(from, to)
                break
            default:        from = today.withDayOfMonth(1); period = "month"
        }

        model.addAttribute("period",   period)
        model.addAttribute("fromDate", from)
        model.addAttribute("toDate",   to)
        model.addAttribute("pnl",   ledgerReports.getProfitAndLoss(from, to))
        model.addAttribute("money", statements.getMoneyFlow(from, to))
        model.addAttribute("dues",  statements.getDues(ledgerReports.getBalanceSheet(to)))
        model.addAttribute("stock", inventoryService.getProductWiseSummary())
        return "reports"
    }
}
