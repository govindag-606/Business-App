package com.trading.app.controller

import com.trading.app.dto.AccountForm
import com.trading.app.entity.account.Account
import com.trading.app.entity.account.AccountCategory
import com.trading.app.entity.account.AccountType
import com.trading.app.service.AccountService
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.validation.BindingResult
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.mvc.support.RedirectAttributes
import jakarta.validation.Valid

@Controller
class AccountController {

    private static final Logger log = LoggerFactory.getLogger(AccountController.class)

    private final AccountService accountService
    private final com.trading.app.service.AccountTransferService accountTransferService
    private final com.trading.app.service.LoanService loanService

    AccountController(AccountService accountService,
                      com.trading.app.service.AccountTransferService accountTransferService,
                      com.trading.app.service.LoanService loanService) {
        this.accountService = accountService
        this.accountTransferService = accountTransferService
        this.loanService = loanService
    }

    @ModelAttribute("categories")
    AccountCategory[] categories() {
        AccountCategory.values()
    }

    // A category that contradicts the type would put the account on the wrong side of the reports.
    private static void checkCategory(AccountForm form, BindingResult result) {
        def type = AccountType.values().find { it.name() == form.type }
        if (type && form.category && form.category != AccountService.categoryFor(type)?.name()) {
            result.rejectValue("category", "category.mismatch",
                "Category does not match the account type: Cash and Bank are ASSET, Loan is LIABILITY.")
        }
    }

    @GetMapping("/accounts")
    String accounts(Model model) {
        model.addAttribute("summary", accountService.getBalanceSummary())
        model.addAttribute("recentTransfers", accountTransferService.getRecentTransfers())
        model.addAttribute("loanEntries", loanService.entries())
        return "accounts"
    }

    @GetMapping("/accounts/new")
    String newAccountForm(Model model) {
        def hasCashAccount = accountService.getAllAccounts().any { it.type == AccountType.CASH }
        model.addAttribute("form", new AccountForm())
        model.addAttribute("hasCashAccount", hasCashAccount)
        model.addAttribute("isEditing", false)
        model.addAttribute("editingCashAccount", false)
        return "account-form"
    }

    @PostMapping("/accounts")
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('FIRM_EDITOR')")
    String createAccount(@ModelAttribute("form") @Valid AccountForm form,
                         BindingResult result,
                         Model model,
                         RedirectAttributes redirectAttributes) {
        checkCategory(form, result)
        if (result.hasErrors()) {
            def hasCashAccount = accountService.getAllAccounts().any { it.type == AccountType.CASH }
            model.addAttribute("hasCashAccount", hasCashAccount)
            model.addAttribute("isEditing", false)
            model.addAttribute("editingCashAccount", false)
            return "account-form"
        }

        def account = new Account(
            accountHolderName: form.accountHolderName,
            type: AccountType.valueOf(form.type),
            category: form.category ? AccountCategory.valueOf(form.category) : null,
            bankName: form.bankName,
            accountNumber: form.accountNumber,
            ifscCode: form.ifscCode,
            bankBranch: form.bankBranch,
            openingBalance: form.openingBalance ?: 0.0
        )
        accountService.createAccount(account)
        redirectAttributes.addFlashAttribute("success", "Account created successfully.")
        return "redirect:/accounts"
    }

    @GetMapping("/accounts/{id}/edit")
    String editAccountForm(@PathVariable("id") Long id, Model model) {
        def account = accountService.getById(id)
        def hasCashAccount = accountService.getAllAccounts().any { it.type == AccountType.CASH }

        def form = new AccountForm(
            accountHolderName: account.accountHolderName,
            type: account.type.name(),
            category: account.category?.name(),
            bankName: account.bankName,
            accountNumber: account.accountNumber,
            ifscCode: account.ifscCode,
            bankBranch: account.bankBranch,
            openingBalance: account.openingBalance
        )
        model.addAttribute("form", form)
        model.addAttribute("account", account)
        model.addAttribute("hasCashAccount", hasCashAccount)
        model.addAttribute("isEditing", true)
        model.addAttribute("editingCashAccount", account.type == AccountType.CASH)
        // Opening balance editable only while account has zero activity. Flag drives the
        // template's readonly state and help text; service re-enforces on POST.
        model.addAttribute("openingBalanceEditable", accountService.isAccountUnused(id))
        return "account-form"
    }

    @PostMapping("/accounts/{id}")
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('FIRM_EDITOR')")
    String updateAccount(@PathVariable("id") Long id,
                         @ModelAttribute("form") @Valid AccountForm form,
                         BindingResult result,
                         Model model,
                         RedirectAttributes redirectAttributes) {
        checkCategory(form, result)
        if (result.hasErrors()) {
            def account = accountService.getById(id)
            def hasCashAccount = accountService.getAllAccounts().any { it.type == AccountType.CASH }
            model.addAttribute("account", account)
            model.addAttribute("hasCashAccount", hasCashAccount)
            model.addAttribute("isEditing", true)
            model.addAttribute("editingCashAccount", account.type == AccountType.CASH)
            return "account-form"
        }

        accountService.updateAccount(id,
            AccountType.valueOf(form.type),
            form.accountHolderName,
            form.bankName,
            form.accountNumber,
            form.ifscCode,
            form.bankBranch,
            form.openingBalance ?: 0.0)
        redirectAttributes.addFlashAttribute("success", "Account updated successfully.")
        return "redirect:/accounts"
    }

    @PostMapping("/accounts/{id}/deactivate")
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('FIRM_ADMIN')")
    String deactivateAccount(@PathVariable("id") Long id, RedirectAttributes redirectAttributes) {
        try {
            def account = accountService.getById(id)
            accountService.deactivateAccount(id)
            redirectAttributes.addFlashAttribute("success",
                "Account '${account.accountHolderName}' hidden. Existing bills are untouched.")
        } catch (com.trading.app.exception.DomainException | IllegalArgumentException | IllegalStateException e) {
            redirectAttributes.addFlashAttribute("error", e.message)
        }
        return "redirect:/accounts"
    }
}
