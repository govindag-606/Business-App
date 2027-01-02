package com.trading.app.controller

import com.trading.app.exception.ValidationException
import com.trading.app.service.ReconciliationService
import com.trading.app.util.InputValidator
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.*
import org.springframework.web.multipart.MultipartFile
import org.springframework.web.servlet.mvc.support.RedirectAttributes

/** Bank statement check: reads the statement of one bank account and shows what only the bank or only the books have. */
@Controller
@RequestMapping("/reconciliation")
class ReconciliationController {

    private final ReconciliationService reconciliationService
    private final InputValidator inputValidator

    ReconciliationController(ReconciliationService reconciliationService, InputValidator inputValidator) {
        this.reconciliationService = reconciliationService
        this.inputValidator = inputValidator
    }

    @GetMapping
    String page(Model model, @RequestParam(name = "account", required = false) Long accountId) {
        def banks = reconciliationService.bankAccounts()
        def account = banks.find { it.id == accountId } ?: banks.find()
        model.addAttribute("banks", banks)
        model.addAttribute("account", account)
        if (account) model.addAttribute("check", reconciliationService.overview(account.id))
        return "reconciliation"
    }

    @PostMapping("/import")
    @PreAuthorize("hasRole('FIRM_EDITOR')")
    String read(@RequestParam("file") MultipartFile file, @RequestParam(name = "accountId", required = false) Long accountId, RedirectAttributes redirect) {
        if (file.isEmpty()) throw new ValidationException("The file is empty.")
        def result = reconciliationService.read(accountId, new String(file.bytes, "UTF-8"))
        redirect.addFlashAttribute("success", "${result.added} new line${result.added == 1 ? '' : 's'} read from the statement." + (result.known ? " ${result.known} were here already." : "") as String)
        if (result.leftOut) redirect.addFlashAttribute("warning", "Left out, without a date or an amount: ${result.leftOut.size()} row${result.leftOut.size() == 1 ? '' : 's'}, first “${result.leftOut[0]}”." as String)
        return back(accountId)
    }

    @PostMapping("/remove-last")
    @PreAuthorize("hasRole('FIRM_EDITOR')")
    String removeLast(@RequestParam("accountId") Long accountId, RedirectAttributes redirect) {
        redirect.addFlashAttribute("success", "${reconciliationService.removeLastFile(accountId)} lines of the last file taken out. The books are as they were." as String)
        return back(accountId)
    }

    @PostMapping("/{id}/match")
    @PreAuthorize("hasRole('FIRM_EDITOR')")
    String match(@PathVariable("id") Long id, @RequestParam(name = "ref", required = false) List<String> refs, @RequestParam(name = "accountId", required = false) Long accountId, RedirectAttributes redirect) {
        inputValidator.validateId(id, "statement line")
        reconciliationService.match(id, refs ?: [])
        redirect.addFlashAttribute("success", "Matched: this line of the bank and the entry belong together.")
        return back(accountId)
    }

    @PostMapping("/{id}/aside")
    @PreAuthorize("hasRole('FIRM_EDITOR')")
    String setAside(@PathVariable("id") Long id, @RequestParam(name = "reason", required = false) String reason, @RequestParam(name = "accountId", required = false) Long accountId, RedirectAttributes redirect) {
        inputValidator.validateId(id, "statement line")
        reconciliationService.setAside(id, reason)
        redirect.addFlashAttribute("success", "Set aside. It stands at the end of the page.")
        return back(accountId)
    }

    @PostMapping("/{id}/reopen")
    @PreAuthorize("hasRole('FIRM_EDITOR')")
    String reopen(@PathVariable("id") Long id, @RequestParam(name = "accountId", required = false) Long accountId, RedirectAttributes redirect) {
        inputValidator.validateId(id, "statement line")
        reconciliationService.reopen(id)
        redirect.addFlashAttribute("success", "The line is looked for again.")
        return back(accountId)
    }

    private static String back(Long accountId) { accountId == null ? "redirect:/reconciliation" : "redirect:/reconciliation?account=${accountId}" }
}
