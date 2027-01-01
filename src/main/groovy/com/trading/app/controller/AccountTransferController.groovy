package com.trading.app.controller

import com.trading.app.dto.BulkReconcileRequest
import com.trading.app.service.AccountTransferService
import com.trading.app.service.AccountService
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.*
import org.springframework.security.access.prepost.PreAuthorize
import jakarta.validation.Valid

/**
 * Account transfers UI is embedded in /accounts (ISSUE-03). This controller handles the
 * POST + reconcile endpoints under /transfers but no longer renders its own page.
 */
@Controller
@RequestMapping("/transfers")
class AccountTransferController {

    private final AccountTransferService transferService
    private final AccountService accountService
    private final com.trading.app.util.InputValidator inputValidator

    AccountTransferController(AccountTransferService transferService, AccountService accountService, com.trading.app.util.InputValidator inputValidator) {
        this.transferService = transferService
        this.accountService = accountService
        this.inputValidator = inputValidator
    }

    /** Create new internal transfer. */
    @PostMapping
    @PreAuthorize("hasRole('FIRM_EDITOR')")
    String createTransfer(@RequestParam Long fromAccountId,
                          @RequestParam Long toAccountId,
                          @RequestParam BigDecimal amount,
                          @RequestParam(required = false) String description,
                          @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate transferDate,
                          org.springframework.web.servlet.mvc.support.RedirectAttributes redirectAttributes) {
        try {
            inputValidator.validateId(fromAccountId, "fromAccount")
            inputValidator.validateId(toAccountId, "toAccount")
            inputValidator.validateAmount(amount)
            transferService.createTransfer(fromAccountId, toAccountId, amount, description ?: "", transferDate)
            redirectAttributes.addFlashAttribute("success", "Transfer of ₹${amount} recorded.")
        } catch (com.trading.app.exception.DomainException | IllegalArgumentException | IllegalStateException e) {
            redirectAttributes.addFlashAttribute("error", e.message)
        }
        return "redirect:/accounts"
    }

    /** NEW-A delete transfer; posts a today-dated journal reversal (owner-approved 2026-12-30). */
    @PostMapping("/{transferId}/delete")
    @PreAuthorize("hasRole('FIRM_ADMIN')")
    String deleteTransfer(@PathVariable Long transferId,
                          org.springframework.web.servlet.mvc.support.RedirectAttributes redirectAttributes) {
        try {
            inputValidator.validateId(transferId, "transfer")
            transferService.deleteTransfer(transferId)
            redirectAttributes.addFlashAttribute("success", "Transfer deleted; reversal posted in today's journal.")
        } catch (com.trading.app.exception.DomainException | IllegalArgumentException | IllegalStateException e) {
            redirectAttributes.addFlashAttribute("error", e.message)
        }
        return "redirect:/accounts"
    }

    /** Mark transfer as reconciled (matched to bank statement). */
    @PostMapping("/{transferId}/reconcile")
    @PreAuthorize("hasRole('FIRM_EDITOR')")
    String reconcileTransfer(@PathVariable Long transferId,
                             org.springframework.web.servlet.mvc.support.RedirectAttributes redirectAttributes) {
        try {
            transferService.reconcileTransfer(transferId)
            redirectAttributes.addFlashAttribute("success", "Transfer reconciled.")
        } catch (com.trading.app.exception.DomainException | IllegalArgumentException | IllegalStateException e) {
            redirectAttributes.addFlashAttribute("error", e.message)
        }
        return "redirect:/accounts"
    }

    /** Bulk reconcile — kept for programmatic callers. */
    @PostMapping("/api/bulk-reconcile")
    @PreAuthorize("hasRole('FIRM_EDITOR')")
    @ResponseBody
    Map<String, Object> bulkReconcile(@Valid @RequestBody BulkReconcileRequest request) {
        def reconciled = []
        def failed = []

        request.transferIds.each { id ->
            try {
                transferService.reconcileTransfer(id)
                reconciled.add(id)
            } catch (Exception e) {
                failed.add([id: id, error: "Could not reconcile this transfer."])
            }
        }

        return [
            reconciled: reconciled,
            failedCount: failed.size(),
            failures: failed
        ]
    }
}
