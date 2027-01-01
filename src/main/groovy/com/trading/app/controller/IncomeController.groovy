package com.trading.app.controller

import com.trading.app.entity.Income
import com.trading.app.entity.IncomeCategory
import com.trading.app.service.AccountService
import com.trading.app.service.IncomeService
import com.trading.app.util.InputValidator
import jakarta.validation.Valid
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.validation.BindingResult
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.mvc.support.RedirectAttributes

import java.time.LocalDate

@Controller
class IncomeController {

    private final IncomeService incomeService
    private final AccountService accountService
    private final InputValidator inputValidator

    IncomeController(IncomeService incomeService, AccountService accountService, InputValidator inputValidator) {
        this.incomeService = incomeService
        this.accountService = accountService
        this.inputValidator = inputValidator
    }

    // NEW-L (owner-approved 2026-12-30): whitelist bindable fields. account and category are
    // set in the handler from their own @RequestParam; closedAt, firmId, id, financialYear
    // must never be settable from the form.
    @InitBinder("income")
    void initIncomeBinder(org.springframework.web.bind.WebDataBinder binder) {
        binder.setAllowedFields(
            "incomeDate", "amount", "description",
            "receivedFrom", "referenceNumber", "remarks"
        )
    }

    @GetMapping("/income")
    String income(Model model) {
        def all = incomeService.getAllIncome()
        model.addAttribute("entries", all)
        model.addAttribute("total", all.sum { it.amount } ?: 0.0G)
        return "income"
    }

    @GetMapping("/income/new")
    String newIncomeForm(@RequestParam(required=false) String category, Model model) {
        def income = new Income(incomeDate: LocalDate.now())
        if (category) {
            try { income.category = IncomeCategory.valueOf(category) } catch (Exception ignored) {}
        }
        model.addAttribute("income", income)
        model.addAttribute("accounts", accountService.getAssetAccounts())
        model.addAttribute("categories", IncomeCategory.values())
        return "income-form"
    }

    @PostMapping("/income")
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('FIRM_EDITOR')")
    String createIncome(@Valid @ModelAttribute("income") Income income,
                        BindingResult result,
                        @RequestParam("accountId") Long accountId,
                        @RequestParam("category") String category,
                        Model model,
                        RedirectAttributes redirectAttributes) {
        if (result.hasErrors()) {
            model.addAttribute("accounts", accountService.getAssetAccounts())
            model.addAttribute("categories", IncomeCategory.values())
            return "income-form"
        }
        try {
            income.account = accountService.getById(accountId)
            income.category = IncomeCategory.valueOf(category)
            incomeService.createIncome(income)
            redirectAttributes.addFlashAttribute("success", "Income recorded successfully.")
        } catch (com.trading.app.exception.DomainException | IllegalArgumentException | IllegalStateException e) {
            redirectAttributes.addFlashAttribute("error", e.message)
        }
        return "redirect:/income"
    }

    @GetMapping("/income/{id}/edit")
    String editIncomeForm(@PathVariable("id") Long id, Model model) {
        def existing = incomeService.getById(id)
        model.addAttribute("income", existing)
        model.addAttribute("editingId", id)
        model.addAttribute("accounts", accountService.getAssetAccounts())
        model.addAttribute("categories", IncomeCategory.values())
        return "income-form"
    }

    @PostMapping("/income/{id}")
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('FIRM_EDITOR')")
    String updateIncome(@PathVariable("id") Long id,
                        @Valid @ModelAttribute("income") Income income,
                        BindingResult result,
                        @RequestParam("accountId") Long accountId,
                        @RequestParam("category") String category,
                        Model model,
                        RedirectAttributes redirectAttributes) {
        if (result.hasErrors()) {
            model.addAttribute("accounts", accountService.getAssetAccounts())
            model.addAttribute("categories", IncomeCategory.values())
            model.addAttribute("editingId", id)
            return "income-form"
        }
        try {
            income.account = accountService.getById(accountId)
            income.category = IncomeCategory.valueOf(category)
            incomeService.updateIncome(id, income)
            redirectAttributes.addFlashAttribute("success", "Income updated; old journal reversed and re-posted.")
        } catch (com.trading.app.exception.DomainException | IllegalArgumentException | IllegalStateException e) {
            redirectAttributes.addFlashAttribute("error", e.message)
            return "redirect:/income/${id}/edit"
        }
        return "redirect:/income"
    }

    @PostMapping("/income/{id}/delete")
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('FIRM_ADMIN')")
    String deleteIncome(@PathVariable("id") Long id, RedirectAttributes redirectAttributes) {
        try {
            incomeService.deleteIncome(id)
            redirectAttributes.addFlashAttribute("success", "Income deleted.")
        } catch (com.trading.app.exception.DomainException | IllegalArgumentException | IllegalStateException e) {
            redirectAttributes.addFlashAttribute("error", e.message)
        }
        return "redirect:/income"
    }
}
