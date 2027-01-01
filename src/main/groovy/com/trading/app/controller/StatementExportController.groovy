package com.trading.app.controller

import com.trading.app.service.FirmSettingsService
import com.trading.app.service.LedgerReportService
import com.trading.app.service.StatementService
import com.trading.app.util.CsvEscaper
import com.trading.app.util.FinancialYears
import com.trading.app.util.InputValidator
import com.trading.app.util.StatementCsv
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.stereotype.Controller
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestParam

import java.time.LocalDate

/** Accounting statements as CSV in the standard (Tally) group names, for a CA. Layout: StatementCsv. */
@Controller
@PreAuthorize("hasAuthority('CAP_EXPORT')")
class StatementExportController {

    private final LedgerReportService ledgerReports
    private final StatementService statements
    private final FirmSettingsService firmSettings

    StatementExportController(LedgerReportService ledgerReports, StatementService statements, FirmSettingsService firmSettings) {
        this.ledgerReports = ledgerReports
        this.statements = statements
        this.firmSettings = firmSettings
    }

    @GetMapping("/balance-sheet/export")
    ResponseEntity<byte[]> balanceSheet(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        LocalDate on = asOf ?: LocalDate.now()
        CsvEscaper.download("balance-sheet-${on}.csv", StatementCsv.balanceSheet(firmSettings.getSettings(), statements.getBalanceSheet(on)))
    }

    @GetMapping("/pnl/export")
    ResponseEntity<byte[]> profitAndLoss(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                         @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        def (LocalDate f, LocalDate t) = period(from, to)
        CsvEscaper.download("profit-and-loss-${f}-to-${t}.csv", StatementCsv.profitAndLoss(firmSettings.getSettings(), ledgerReports.getProfitAndLoss(f, t)))
    }

    @GetMapping("/trial-balance/export")
    ResponseEntity<byte[]> trialBalance(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        LocalDate on = asOf ?: LocalDate.now()
        CsvEscaper.download("trial-balance-${on}.csv", StatementCsv.trialBalance(firmSettings.getSettings(), ledgerReports.getTrialBalance(on)))
    }

    @GetMapping("/day-book/export")
    ResponseEntity<byte[]> dayBook(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                   @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        def (LocalDate f, LocalDate t) = period(from, to)
        def entries = ledgerReports.getDayBook(f, t)
        CsvEscaper.download("day-book-${f}-to-${t}.csv",
            StatementCsv.dayBook(firmSettings.getSettings(), entries, ledgerReports.getDayBookTotals(entries), f, t))
    }

    @GetMapping("/account-ledger/{id}/export")
    ResponseEntity<byte[]> accountLedger(@PathVariable Long id,
                                         @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                         @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        def (LocalDate f, LocalDate t) = period(from, to)
        CsvEscaper.download("ledger-${id}-${f}-to-${t}.csv", StatementCsv.accountLedger(firmSettings.getSettings(), ledgerReports.getAccountLedger(id, f, t)))
    }

    // Default: this financial year so far.
    private static List<LocalDate> period(LocalDate from, LocalDate to) {
        LocalDate t = to ?: LocalDate.now()
        LocalDate f = from ?: FinancialYears.startOf(t)
        InputValidator.validatePeriod(f, t)
        return [f, t]
    }
}
