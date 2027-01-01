package com.trading.app.controller

import com.trading.app.service.LedgerReportService
import com.trading.app.service.StatementService
import com.trading.app.util.FinancialYears
import com.trading.app.util.InputValidator
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestParam

import java.time.LocalDate

/**
 * Reports sourced from the double-entry ledger.
 * Simple URLs the user will see: /balance-sheet, /pnl, /trial-balance, /day-book, /account-ledger.
 * /balance-sheet and /pnl open in plain words; view=detail shows the same figures in the accountant's layout.
 * CSV downloads of the same pages: StatementExportController.
 */
@Controller
class LedgerReportController {

    private final LedgerReportService ledgerReports
    private final StatementService statements

    LedgerReportController(LedgerReportService ledgerReports, StatementService statements) {
        this.ledgerReports = ledgerReports
        this.statements = statements
    }

    @GetMapping("/balance-sheet")
    String balanceSheet(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf,
                        @RequestParam(required = false) String view, Model model) {
        Map statement = statements.getBalanceSheet(asOf ?: LocalDate.now())
        model.addAttribute("statement", statement)
        model.addAttribute("bs", statement.bs)
        model.addAttribute("detail", view == "detail")
        return "balance-sheet"
    }

    @GetMapping("/pnl")
    String profitAndLoss(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                         @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                         @RequestParam(required = false) String view, Model model) {
        LocalDate t = to ?: LocalDate.now()
        LocalDate f = from ?: FinancialYears.startOf(t)
        InputValidator.validatePeriod(f, t)
        model.addAttribute("pnl", ledgerReports.getProfitAndLoss(f, t))
        model.addAttribute("detail", view == "detail")
        return "pnl"
    }

    @GetMapping("/trial-balance")
    String trialBalance(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf, Model model) {
        model.addAttribute("tb", ledgerReports.getTrialBalance(asOf ?: LocalDate.now()))
        return "trial-balance"
    }

    @GetMapping("/day-book")
    String dayBook(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                   @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to, Model model) {
        LocalDate t = to ?: LocalDate.now()
        LocalDate f = from ?: t.minusDays(30)
        InputValidator.validatePeriod(f, t)
        def entries = ledgerReports.getDayBook(f, t)
        model.addAttribute("entries", entries)
        model.addAttribute("totals", ledgerReports.getDayBookTotals(entries))
        model.addAttribute("from", f)
        model.addAttribute("to", t)
        return "day-book"
    }

    @GetMapping("/account-ledger/{id}")
    String accountLedger(@PathVariable Long id,
                         @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                         @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to, Model model) {
        LocalDate t = to ?: LocalDate.now()
        LocalDate f = from ?: t.minusMonths(3)
        InputValidator.validatePeriod(f, t)
        model.addAttribute("ledger", ledgerReports.getAccountLedger(id, f, t))
        return "account-ledger"
    }
}
