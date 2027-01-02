package com.trading.app.controller

import com.trading.app.entity.account.AccountType
import com.trading.app.exception.DomainException
import com.trading.app.service.AccountService
import com.trading.app.service.LoanService
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.servlet.mvc.support.RedirectAttributes

import java.time.LocalDate

/** Loan money received and repaid: enter, correct (?entry=ID) and delete. */
@Controller
class LoanController {

    private final AccountService accountService
    private final LoanService loanService

    LoanController(AccountService accountService, LoanService loanService) {
        this.accountService = accountService
        this.loanService = loanService
    }

    @GetMapping("/loan-receive")
    String receiveForm(@RequestParam(required = false) Long entry, Model model) { form(model, entry, "loan-receive-form") }

    @GetMapping("/loan-repay")
    String repayForm(@RequestParam(required = false) Long entry, Model model) { form(model, entry, "loan-repay-form") }

    private String form(Model model, Long entry, String view) {
        model.addAttribute("liabilityAccounts", accountService.getAllAccounts().findAll { it.type == AccountType.LIABILITY })
        model.addAttribute("bankAccounts",      accountService.getAssetAccounts())
        model.addAttribute("entry",             entry == null ? null : loanService.entry(entry))
        return view
    }

    @PostMapping("/loan-receive")
    @PreAuthorize("hasRole('FIRM_EDITOR')")
    String receive(@RequestParam Long loanAccountId,
                   @RequestParam Long bankAccountId,
                   @RequestParam BigDecimal amount,
                   @RequestParam(required = false) String remarks,
                   @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate receiveDate,
                   @RequestParam(required = false) Long entry,
                   RedirectAttributes redirect) {
        answer(redirect, entry == null ? "Loan received: saved." : "Loan received: corrected.") {
            loanService.receive(loanAccountId, bankAccountId, amount, receiveDate ?: LocalDate.now(), remarks?.trim(), entry)
        }
    }

    @PostMapping("/loan-repay")
    @PreAuthorize("hasRole('FIRM_EDITOR')")
    String repay(@RequestParam Long loanAccountId,
                 @RequestParam Long bankAccountId,
                 @RequestParam BigDecimal principal,
                 @RequestParam(required = false, defaultValue = "0") BigDecimal interest,
                 @RequestParam(required = false) String remarks,
                 @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate paymentDate,
                 @RequestParam(required = false) Long entry,
                 RedirectAttributes redirect) {
        answer(redirect, entry == null ? "Loan paid back: saved." : "Loan paid back: corrected.") {
            loanService.repay(loanAccountId, bankAccountId, principal, interest, paymentDate ?: LocalDate.now(), remarks?.trim(), entry)
        }
    }

    @PostMapping("/loans/{entry}/delete")
    @PreAuthorize("hasRole('FIRM_ADMIN')")
    String delete(@PathVariable("entry") Long entry, RedirectAttributes redirect) {
        answer(redirect, "Loan entry deleted. Its reversal is dated today.") { loanService.delete(entry) }
    }

    private static String answer(RedirectAttributes redirect, String done, Closure action) {
        try {
            action.call()
            redirect.addFlashAttribute("success", done)
        } catch (DomainException | IllegalArgumentException | IllegalStateException e) {
            redirect.addFlashAttribute("error", e.message)
        }
        return "redirect:/accounts"
    }
}
