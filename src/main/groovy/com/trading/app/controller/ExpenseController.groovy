package com.trading.app.controller

import com.trading.app.dto.ExpenseForm
import com.trading.app.entity.Expense
import com.trading.app.entity.ExpenseCategory
import com.trading.app.service.AccountService
import com.trading.app.service.ExpenseService
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.validation.BindingResult
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.mvc.support.RedirectAttributes
import jakarta.validation.Valid

@Controller
class ExpenseController {

    private static final Logger log = LoggerFactory.getLogger(ExpenseController.class)

    private final AccountService accountService
    private final ExpenseService expenseService

    ExpenseController(AccountService accountService, ExpenseService expenseService) {
        this.accountService = accountService
        this.expenseService = expenseService
    }

    @GetMapping("/expenses")
    String expenses(Model model) {
        def all = expenseService.getAllExpenses()
        model.addAttribute("expenses",      all)
        model.addAttribute("totalExpenses", all.sum { it.amount } ?: 0.0)
        model.addAttribute("ownerDrawings", all.findAll { it.category == ExpenseCategory.OWNER_DRAWING }.sum { it.amount } ?: 0.0)
        return "expenses"
    }

    @GetMapping("/expenses/new")
    String newExpenseForm(@org.springframework.web.bind.annotation.RequestParam(required=false) String category,
                          Model model) {
        def form = new ExpenseForm(expenseDate: java.time.LocalDate.now())
        if (category) form.category = category   // pre-fill from dashboard "Owner Took Money" link
        model.addAttribute("form", form)
        model.addAttribute("accounts", accountService.getAssetAccounts())
        model.addAttribute("categories", ExpenseCategory.values())
        return "expense-form"
    }

    @PostMapping("/expenses")
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('FIRM_EDITOR')")
    String createExpense(@ModelAttribute("form") @Valid ExpenseForm form,
                         BindingResult result,
                         Model model,
                         RedirectAttributes redirectAttributes) {
        if (result.hasErrors()) {
            model.addAttribute("accounts", accountService.getAssetAccounts())
            model.addAttribute("categories", ExpenseCategory.values())
            return "expense-form"
        }

        def expense = new Expense(
            expenseDate : form.expenseDate,
            amount      : form.amount,
            category    : ExpenseCategory.valueOf(form.category),
            description : form.description,
            paidTo      : form.paidTo,
            referenceNumber: form.referenceNumber,
            remarks     : form.remarks,
            account     : accountService.getById(form.accountId)
        )
        expenseService.createExpense(expense)
        redirectAttributes.addFlashAttribute("success", "Expense recorded successfully.")
        return "redirect:/expenses"
    }

    @GetMapping("/expenses/{id}/edit")
    String editExpenseForm(@PathVariable("id") Long id, Model model) {
        def existing = expenseService.getById(id)
        def form = new ExpenseForm(
            expenseDate: existing.expenseDate,
            amount: existing.amount,
            category: existing.category?.name(),
            description: existing.description,
            paidTo: existing.paidTo,
            referenceNumber: existing.referenceNumber,
            remarks: existing.remarks,
            accountId: existing.account?.id
        )
        model.addAttribute("form", form)
        model.addAttribute("editingId", id)
        model.addAttribute("accounts", accountService.getAssetAccounts())
        model.addAttribute("categories", ExpenseCategory.values())
        return "expense-form"
    }

    @PostMapping("/expenses/{id}")
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('FIRM_EDITOR')")
    String updateExpense(@PathVariable("id") Long id,
                         @ModelAttribute("form") @Valid ExpenseForm form,
                         BindingResult result,
                         Model model,
                         RedirectAttributes redirectAttributes) {
        if (result.hasErrors()) {
            model.addAttribute("accounts", accountService.getAssetAccounts())
            model.addAttribute("categories", ExpenseCategory.values())
            model.addAttribute("editingId", id)
            return "expense-form"
        }
        try {
            def updates = new Expense(
                expenseDate : form.expenseDate,
                amount      : form.amount,
                category    : ExpenseCategory.valueOf(form.category),
                description : form.description,
                paidTo      : form.paidTo,
                referenceNumber: form.referenceNumber,
                remarks     : form.remarks,
                account     : accountService.getById(form.accountId)
            )
            expenseService.updateExpense(id, updates)
            redirectAttributes.addFlashAttribute("success", "Expense updated.")
        } catch (com.trading.app.exception.DomainException | IllegalArgumentException | IllegalStateException e) {
            redirectAttributes.addFlashAttribute("error", e.message)
            return "redirect:/expenses/${id}/edit"
        }
        return "redirect:/expenses"
    }

    @PostMapping("/expenses/{id}/delete")
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('FIRM_ADMIN')")
    String deleteExpense(@PathVariable("id") Long id, RedirectAttributes redirectAttributes) {
        expenseService.deleteExpense(id)
        redirectAttributes.addFlashAttribute("success", "Expense deleted successfully.")
        return "redirect:/expenses"
    }
}
