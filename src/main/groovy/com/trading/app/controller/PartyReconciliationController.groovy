package com.trading.app.controller

import com.trading.app.service.AccountService
import com.trading.app.service.PartyReconciliationService
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.mvc.support.RedirectAttributes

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
     * Party-statement reconciliation view. Optional ?claimedBalance= to compute variance.
     */
    @GetMapping
    String report(@PathVariable("id") Long id,
                  @RequestParam(name = "claimedBalance", required = false) BigDecimal claimedBalance,
                  Model model) {
        model.addAttribute("report", reconciliationService.getReconciliationReport(id, claimedBalance))
        model.addAttribute("accounts", accountService.getAssetAccounts())
        return "party-reconciliation"
    }

    /**
     * JSON variant for API consumers.
     */
    @GetMapping(produces = "application/json")
    @ResponseBody
    Map reportJson(@PathVariable("id") Long id,
                   @RequestParam(name = "claimedBalance", required = false) BigDecimal claimedBalance) {
        return reconciliationService.getReconciliationReport(id, claimedBalance)
    }

    /**
     * Apply an adjustment to reconcile a confirmed variance.
     */
    @PostMapping("/adjust")
    String adjust(@PathVariable("id") Long id,
                  @RequestParam("variance") BigDecimal variance,
                  @RequestParam("reason") String reason,
                  @RequestParam("accountId") Long accountId,
                  RedirectAttributes redirectAttributes) {
        try {
            reconciliationService.adjustForReconciliation(id, variance, reason, accountId)
            redirectAttributes.addFlashAttribute("success", "Adjustment posted")
        } catch (Exception e) {
            redirectAttributes.addFlashAttribute("error", e.message)
        }
        return "redirect:/parties/${id}/reconciliation"
    }
}
