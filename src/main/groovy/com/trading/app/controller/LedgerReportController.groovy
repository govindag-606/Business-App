package com.trading.app.controller

import com.trading.app.service.LedgerReportService
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam

import java.time.LocalDate

/**
 * New reports (Phase 2) sourced from the double-entry ledger.
 * Simple URLs the user will see: /balance-sheet, /pnl, /trial-balance, /day-book, /account-ledger.
 */
@Controller
class LedgerReportController {

    private final LedgerReportService ledgerReports

    LedgerReportController(LedgerReportService ledgerReports) {
        this.ledgerReports = ledgerReports
    }

    @GetMapping("/balance-sheet")
    String balanceSheet(@RequestParam(required = false) String asOf, Model model) {
        LocalDate on = asOf ? LocalDate.parse(asOf) : LocalDate.now()
        model.addAttribute("bs", ledgerReports.getBalanceSheet(on))
        return "balance-sheet"
    }

    @GetMapping("/pnl")
    String profitAndLoss(@RequestParam(required = false) String from,
                         @RequestParam(required = false) String to, Model model) {
        LocalDate today = LocalDate.now()
        LocalDate f = from ? LocalDate.parse(from) : com.trading.app.util.FinancialYears.startOf(today)
        LocalDate t = to   ? LocalDate.parse(to)   : today
        model.addAttribute("pnl", ledgerReports.getProfitAndLoss(f, t))
        return "pnl"
    }

    @GetMapping("/trial-balance")
    String trialBalance(@RequestParam(required = false) String asOf, Model model) {
        LocalDate on = asOf ? LocalDate.parse(asOf) : LocalDate.now()
        model.addAttribute("tb", ledgerReports.getTrialBalance(on))
        return "trial-balance"
    }

    @GetMapping("/day-book")
    String dayBook(@RequestParam(required = false) String from,
                   @RequestParam(required = false) String to, Model model) {
        LocalDate today = LocalDate.now()
        LocalDate f = from ? LocalDate.parse(from) : today.minusDays(30)
        LocalDate t = to   ? LocalDate.parse(to)   : today
        def entries = ledgerReports.getDayBook(f, t)
        model.addAttribute("entries", entries)
        model.addAttribute("totals", ledgerReports.getDayBookTotals(entries))
        model.addAttribute("from", f)
        model.addAttribute("to", t)
        return "day-book"
    }

    @GetMapping("/account-ledger/{id}")
    String accountLedger(@org.springframework.web.bind.annotation.PathVariable Long id,
                         @RequestParam(required = false) String from,
                         @RequestParam(required = false) String to, Model model) {
        LocalDate today = LocalDate.now()
        LocalDate f = from ? LocalDate.parse(from) : today.minusMonths(3)
        LocalDate t = to   ? LocalDate.parse(to)   : today
        model.addAttribute("ledger", ledgerReports.getAccountLedger(id, f, t))
        return "account-ledger"
    }
}
