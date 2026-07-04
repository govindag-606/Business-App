package com.trading.app.controller

import com.trading.app.dto.BulkReconcileRequest
import com.trading.app.service.AccountTransferService
import com.trading.app.service.AccountService
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.*
import org.springframework.security.access.prepost.PreAuthorize
import jakarta.validation.Valid

@Controller
@RequestMapping("/transfers")
@PreAuthorize("hasRole('ADMIN')")
class AccountTransferController {

    private final AccountTransferService transferService
    private final AccountService accountService

    AccountTransferController(AccountTransferService transferService, AccountService accountService) {
        this.transferService = transferService
        this.accountService = accountService
    }

    /**
     * Show transfer form and list of recent transfers.
     */
    @GetMapping
    String transferPage(Model model) {
        model.addAttribute("accounts", accountService.getAllAccounts())
        model.addAttribute("transfers", transferService.getRecentTransfers())
        return "transfers/index"
    }

    /**
     * Create new internal transfer.
     */
    @PostMapping
    String createTransfer(@RequestParam Long fromAccountId,
                         @RequestParam Long toAccountId,
                         @RequestParam BigDecimal amount,
                         @RequestParam String description) {
        transferService.createTransfer(fromAccountId, toAccountId, amount, description)
        return "redirect:/transfers?success=Transfer created"
    }

    /**
     * Mark transfer as reconciled (matched to bank statement).
     */
    @PostMapping("/{transferId}/reconcile")
    String reconcileTransfer(@PathVariable Long transferId) {
        transferService.reconcileTransfer(transferId)
        return "redirect:/transfers?success=Transfer reconciled"
    }

    /**
     * Bulk reconcile up to 100 transfers per request.
     */
    @PostMapping("/api/bulk-reconcile")
    @ResponseBody
    Map<String, Object> bulkReconcile(@Valid @RequestBody BulkReconcileRequest request) {
        def reconciled = []
        def failed = []

        request.transferIds.each { id ->
            try {
                transferService.reconcileTransfer(id)
                reconciled.add(id)
            } catch (Exception e) {
                failed.add([id: id, error: e.message])
            }
        }

        return [
            reconciled: reconciled,
            failedCount: failed.size(),
            failures: failed
        ]
    }
}
