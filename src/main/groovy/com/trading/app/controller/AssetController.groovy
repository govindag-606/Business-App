package com.trading.app.controller

import com.trading.app.entity.Asset
import com.trading.app.service.AccountService
import com.trading.app.service.AssetService
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.mvc.support.RedirectAttributes
import java.time.LocalDate

@Controller
class AssetController {

    private final AssetService assetService
    private final AccountService accountService

    AssetController(AssetService assetService, AccountService accountService) {
        this.assetService = assetService
        this.accountService = accountService
    }

    // NEW-L (owner-approved 2026-12-30): whitelist bindable fields; accumulatedDepreciation,
    // disposedOn-after-the-fact, ownerUserId etc. must not be settable from the form.
    @InitBinder("asset")
    void initAssetBinder(org.springframework.web.bind.WebDataBinder binder) {
        binder.setAllowedFields(
            "name", "description", "acquiredOn",
            "cost", "depreciationRatePercent", "disposedOn"
        )
    }

    @GetMapping("/assets")
    String list(Model model) {
        def assets = assetService.getAll()
        LocalDate today = LocalDate.now()
        def rows = assets.collect { a -> [asset: a, value: a.valueAt(today)] }
        model.addAttribute("rows", rows)
        model.addAttribute("totalValue", rows.sum { it.value } ?: 0.0G)
        model.addAttribute("accounts", accountService.getAssetAccounts())  // for dispose-modal account dropdown
        return "assets"
    }

    @GetMapping("/assets/new")
    String newForm(Model model) {
        model.addAttribute("asset", new Asset(acquiredOn: LocalDate.now()))
        model.addAttribute("accounts", accountService.getAssetAccounts())
        return "asset-form"
    }

    @PostMapping("/assets")
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('FIRM_EDITOR')")
    String create(@ModelAttribute("asset") Asset asset,
                  @RequestParam(name = "paidFromAccountId", required = false) Long paidFromAccountId,
                  RedirectAttributes redirect) {
        assetService.create(asset, paidFromAccountId)
        redirect.addFlashAttribute("success", "Asset recorded.")
        return "redirect:/assets"
    }

    @GetMapping("/assets/{id}/edit")
    String editForm(@PathVariable("id") Long id, Model model) {
        model.addAttribute("asset", assetService.getById(id))
        model.addAttribute("accounts", accountService.getAssetAccounts())
        return "asset-form"
    }

    @PostMapping("/assets/{id}")
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('FIRM_EDITOR')")
    String update(@PathVariable("id") Long id, @ModelAttribute("asset") Asset asset, RedirectAttributes redirect) {
        assetService.update(id, asset)
        redirect.addFlashAttribute("success", "Asset updated.")
        return "redirect:/assets"
    }

    @PostMapping("/assets/{id}/delete")
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('FIRM_ADMIN')")
    String delete(@PathVariable("id") Long id, RedirectAttributes redirect) {
        assetService.delete(id)
        redirect.addFlashAttribute("success", "Asset removed.")
        return "redirect:/assets"
    }

    // Phase 4b: record straight-line depreciation for all held assets for a period.
    // Posts Dr Depreciation / Cr Fixed Assets for each asset proportional to days held.
    @PostMapping("/assets/record-depreciation")
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('FIRM_EDITOR')")
    String recordDepreciation(RedirectAttributes redirect) {
        try {
            int posted = assetService.recordDepreciationForCurrentMonth()
            redirect.addFlashAttribute("success", "Depreciation posted for ${posted} asset(s) this month.")
        } catch (Exception e) {
            redirect.addFlashAttribute("error", "Depreciation posting failed: ${e.message}")
        }
        return "redirect:/assets"
    }

    @PostMapping("/assets/{id}/dispose")
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('FIRM_EDITOR')")
    String dispose(@PathVariable("id") Long id,
                   @RequestParam("disposedOn") String disposedOnStr,
                   @RequestParam(value = "proceeds", required = false, defaultValue = "0") BigDecimal proceeds,
                   @RequestParam(value = "bankAccountId", required = false) Long bankAccountId,
                   RedirectAttributes redirect) {
        try {
            LocalDate disposedOn = LocalDate.parse(disposedOnStr)
            assetService.dispose(id, disposedOn, proceeds, bankAccountId)
            redirect.addFlashAttribute("success", "Asset disposed and journal posted.")
        } catch (Exception e) {
            redirect.addFlashAttribute("error", "Disposal failed: ${e.message}")
        }
        return "redirect:/assets"
    }
}
