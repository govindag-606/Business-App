package com.trading.app.controller

import com.trading.app.dto.AccountForm
import com.trading.app.entity.account.Account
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

    AccountController(AccountService accountService) {
        this.accountService = accountService
    }

    @GetMapping("/accounts")
    String accounts(Model model) {
        model.addAttribute("summary", accountService.getBalanceSummary())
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
    String createAccount(@ModelAttribute("form") @Valid AccountForm form,
                         BindingResult result,
                         Model model,
                         RedirectAttributes redirectAttributes) {
        if (result.hasErrors()) {
            def hasCashAccount = accountService.getAllAccounts().any { it.type == AccountType.CASH }
            model.addAttribute("hasCashAccount", hasCashAccount)
            model.addAttribute("isEditing", false)
            model.addAttribute("editingCashAccount", false)
            return "account-form"
        }

        def account = new Account(
            name: form.name,
            type: AccountType.valueOf(form.type),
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
            name: account.name,
            type: account.type.name(),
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
        return "account-form"
    }

    @PostMapping("/accounts/{id}")
    String updateAccount(@PathVariable("id") Long id,
                         @ModelAttribute("form") @Valid AccountForm form,
                         BindingResult result,
                         Model model,
                         RedirectAttributes redirectAttributes) {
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
            form.name,
            form.bankName,
            form.accountNumber,
            form.ifscCode,
            form.bankBranch,
            form.openingBalance ?: 0.0)
        redirectAttributes.addFlashAttribute("success", "Account updated successfully.")
        return "redirect:/accounts"
    }
}
