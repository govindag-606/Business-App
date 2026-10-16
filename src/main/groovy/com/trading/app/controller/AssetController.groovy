package com.trading.app.controller

import com.trading.app.entity.Asset
import com.trading.app.service.AssetService
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.mvc.support.RedirectAttributes
import java.time.LocalDate

@Controller
class AssetController {

    private final AssetService assetService

    AssetController(AssetService assetService) {
        this.assetService = assetService
    }

    @GetMapping("/assets")
    String list(Model model) {
        def assets = assetService.getAll()
        LocalDate today = LocalDate.now()
        def rows = assets.collect { a -> [asset: a, value: a.valueAt(today)] }
        model.addAttribute("rows", rows)
        model.addAttribute("totalValue", rows.sum { it.value } ?: 0.0G)
        return "assets"
    }

    @GetMapping("/assets/new")
    String newForm(Model model) {
        model.addAttribute("asset", new Asset(acquiredOn: LocalDate.now()))
        return "asset-form"
    }

    @PostMapping("/assets")
    String create(@ModelAttribute("asset") Asset asset, RedirectAttributes redirect) {
        assetService.create(asset)
        redirect.addFlashAttribute("success", "Asset recorded.")
        return "redirect:/assets"
    }

    @GetMapping("/assets/{id}/edit")
    String editForm(@PathVariable("id") Long id, Model model) {
        model.addAttribute("asset", assetService.getById(id))
        return "asset-form"
    }

    @PostMapping("/assets/{id}")
    String update(@PathVariable("id") Long id, @ModelAttribute("asset") Asset asset, RedirectAttributes redirect) {
        assetService.update(id, asset)
        redirect.addFlashAttribute("success", "Asset updated.")
        return "redirect:/assets"
    }

    // Destructive: POST only, protected by Spring Security's default CSRF filter.
    @PostMapping("/assets/{id}/delete")
    String delete(@PathVariable("id") Long id, RedirectAttributes redirect) {
        assetService.delete(id)
        redirect.addFlashAttribute("success", "Asset removed.")
        return "redirect:/assets"
    }
}
