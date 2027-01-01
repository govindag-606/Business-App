package com.trading.app.controller

import com.trading.app.service.AccountService
import com.trading.app.service.PartyReconciliationService
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.mvc.support.RedirectAttributes

import java.time.LocalDate

@Controller
@RequestMapping("/parties/{id}/reconciliation")
class PartyReconciliationController {

    private final PartyReconciliationService reconciliationService
    private final AccountService accountService

    PartyReconciliationController(PartyReconciliationService reconciliationService,
                                  AccountService accountService) {
        this.reconciliationService = reconciliationService
        this.accountService = accountService
    }

    /**
     * Party-statement reconciliation view. Optional ?claimedBalance= to compute variance, ?asOfDate= (default today).
     */
    @GetMapping
    String report(@PathVariable("id") Long id,
                  @RequestParam(name = "claimedBalance", required = false) BigDecimal claimedBalance,
                  @RequestParam(name = "asOfDate", required = false)
                  @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOfDate,
                  Model model) {
        model.addAttribute("report", reconciliationService.getReconciliationReport(id, claimedBalance, asOfDate))
        model.addAttribute("accounts", accountService.getAssetAccounts())
        return "party-reconciliation"
    }

    /**
     * JSON variant for API consumers.
     */
    @GetMapping(produces = "application/json")
    @ResponseBody
    Map reportJson(@PathVariable("id") Long id,
                   @RequestParam(name = "claimedBalance", required = false) BigDecimal claimedBalance,
                   @RequestParam(name = "asOfDate", required = false)
                   @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOfDate) {
        return reconciliationService.getReconciliationReport(id, claimedBalance, asOfDate)
    }

    /**
     * Apply an adjustment to reconcile a confirmed variance.
     */
    @PostMapping("/adjust")
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('FIRM_EDITOR')")
    String adjust(@PathVariable("id") Long id,
                  @RequestParam("variance") BigDecimal variance,
                  @RequestParam("reason") String reason,
                  @RequestParam("accountId") Long accountId,
                  RedirectAttributes redirectAttributes) {
        try {
            reconciliationService.adjustForReconciliation(id, variance, reason, accountId)
            redirectAttributes.addFlashAttribute("success", "Adjustment posted")
        } catch (com.trading.app.exception.DomainException | IllegalArgumentException | IllegalStateException e) {
            redirectAttributes.addFlashAttribute("error", e.message)
        }
        return "redirect:/parties/${id}/reconciliation"
    }
}
