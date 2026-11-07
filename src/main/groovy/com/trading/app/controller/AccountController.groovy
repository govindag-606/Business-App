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
    private final com.trading.app.service.AccountTransferService accountTransferService

    AccountController(AccountService accountService,
                      com.trading.app.service.AccountTransferService accountTransferService) {
        this.accountService = accountService
        this.accountTransferService = accountTransferService
    }

    @GetMapping("/accounts")
    String accounts(Model model) {
        model.addAttribute("summary", accountService.getBalanceSummary())
        model.addAttribute("recentTransfers", accountTransferService.getRecentTransfers())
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
            accountHolderName: form.accountHolderName,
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
            accountHolderName: account.accountHolderName,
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
        // Opening balance editable only while account has zero activity. Flag drives the
        // template's readonly state and help text; service re-enforces on POST.
        model.addAttribute("openingBalanceEditable", accountService.isAccountUnused(id))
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
    String deactivateAccount(@PathVariable("id") Long id, RedirectAttributes redirectAttributes) {
        try {
            def account = accountService.getById(id)
            accountService.deactivateAccount(id)
            redirectAttributes.addFlashAttribute("success",
                "Account '${account.accountHolderName}' hidden. Existing bills are untouched.")
        } catch (Exception e) {
            redirectAttributes.addFlashAttribute("error", e.message)
        }
        return "redirect:/accounts"
    }
}
