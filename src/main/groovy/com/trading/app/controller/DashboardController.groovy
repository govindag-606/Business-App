package com.trading.app.controller

import com.trading.app.service.*
import com.trading.app.util.FinancialYears
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.GetMapping

import java.time.LocalDate

@Controller
class DashboardController {

    private final PartyService partyService
    private final InventoryService inventoryService
    private final StatementService statements
    private final AccountService accountService
    private final FirmSettingsService firmSettingsService
    private final StockAlertService stockAlertService
    private final PartyRankingService partyRankingService
    private final LedgerReportService ledgerReports

    DashboardController(PartyService partyService, InventoryService inventoryService, StatementService statements, AccountService accountService, FirmSettingsService firmSettingsService, StockAlertService stockAlertService, PartyRankingService partyRankingService, LedgerReportService ledgerReports) {
        this.partyService = partyService
        this.inventoryService = inventoryService
        this.statements = statements
        this.accountService = accountService
        this.firmSettingsService = firmSettingsService
        this.stockAlertService = stockAlertService
        this.partyRankingService = partyRankingService
        this.ledgerReports = ledgerReports
    }

    @GetMapping("/")
    String dashboard(Model model) {
        // Admins have no firm data of their own — send them straight to user management.
        def auth = SecurityContextHolder.getContext().getAuthentication()
        if (auth != null && auth.getAuthorities().any { it.getAuthority() == "ROLE_ADMIN" }) {
            return "redirect:/admin/firms"
        }

        def parties       = partyService.getAllPartiesWithRefreshedBalances()
        def stock         = inventoryService.getProductWiseSummary()
        def today         = LocalDate.now()
        def accountSum    = accountService.getBalanceSummary()
        def firmSettings  = firmSettingsService.getSettings()
        def bs            = ledgerReports.getBalanceSheet(today)

        model.addAttribute("totalStockValue",   stock.totalValue)
        model.addAttribute("recentParties",     parties.take(5))
        model.addAttribute("stockItems",        stock.stockSummary)
        model.addAttribute("accountSummary",    accountSum)
        model.addAttribute("firmSettings",      firmSettings)
        model.addAttribute("overduePartyCount", partyRankingService.countOverdueParties(parties))
        model.addAttribute("lowStockAlerts",    stockAlertService.getLowStockAlerts())
        model.addAttribute("dues",              statements.getDues(bs))
        model.addAttribute("topSalesCustomers", partyRankingService.getTopSalesCustomers(5))
        model.addAttribute("bs", bs)
        // Sales and profit per period, from the same P&L the accountant sees.
        model.addAttribute("performance", [
            [label: 'Today',      period: 'today', pnl: ledgerReports.getProfitAndLoss(today, today)],
            [label: 'This month', period: 'month', pnl: ledgerReports.getProfitAndLoss(today.withDayOfMonth(1), today)],
            [label: 'This year',  period: 'year',  pnl: ledgerReports.getProfitAndLoss(FinancialYears.startOf(today), today)]
        ])
        return "dashboard"
    }
}
