package com.trading.app.controller

import com.trading.app.service.*
import com.trading.app.service.LedgerReportService
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.GetMapping

import java.time.LocalDate

@Controller
class DashboardController {

    private static final Logger log = LoggerFactory.getLogger(DashboardController.class)

    private final PartyService partyService
    private final ProductService productService
    private final InventoryService inventoryService
    private final ReportService reportService
    private final AccountService accountService
    private final FirmSettingsService firmSettingsService
    private final StockAlertService stockAlertService
    private final PartyRankingService partyRankingService
    private final LedgerReportService ledgerReports

    DashboardController(PartyService partyService, ProductService productService, InventoryService inventoryService, ReportService reportService, AccountService accountService, FirmSettingsService firmSettingsService, StockAlertService stockAlertService, PartyRankingService partyRankingService, LedgerReportService ledgerReports) {
        this.partyService = partyService
        this.productService = productService
        this.inventoryService = inventoryService
        this.reportService = reportService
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
            return "redirect:/admin/users"
        }

        def parties       = partyService.getAllPartiesWithRefreshedBalances()
        def products      = productService.getAllProducts()
        def stock         = inventoryService.getProductWiseSummary()
        def today         = LocalDate.now()
        def ledger        = reportService.getDailyLedger(today, today)
        def accountSum    = accountService.getBalanceSummary()
        def firmSettings  = firmSettingsService.getSettings()
        def bs            = ledgerReports.getBalanceSheet(today)

        model.addAttribute("totalParties",      parties.size())
        model.addAttribute("totalProducts",     products.size())
        model.addAttribute("totalStockValue",   stock.totalValue)
        model.addAttribute("todayTransactions", (ledger.purchases?.size() ?: 0) + (ledger.sales?.size() ?: 0))
        model.addAttribute("recentParties",     parties.take(5))
        model.addAttribute("stockItems",        stock.stockSummary)
        model.addAttribute("accountSummary",    accountSum)
        model.addAttribute("firmSettings",      firmSettings)
        model.addAttribute("overduePartyCount", partyRankingService.countOverdueParties(parties))
        model.addAttribute("lowStockAlerts",    stockAlertService.getLowStockAlerts())
        model.addAttribute("topDebtors",        partyRankingService.getTopDebtors(5))
        model.addAttribute("topCreditors",      partyRankingService.getTopCreditors(5))
        model.addAttribute("topSalesCustomers", partyRankingService.getTopSalesCustomers(5))
        model.addAttribute("bs", bs)
        // NEW-P: journal-sourced totals for today so the dashboard headline matches P&L.
        model.addAttribute("todayJournal", ledger?.journal)
        return "dashboard"
    }
}
