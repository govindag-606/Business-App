package com.trading.app.controller

import com.trading.app.dto.BulkReconcileRequest
import com.trading.app.service.AccountTransferService
import com.trading.app.service.AccountService
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.validation.annotation.Validated
import org.springframework.web.bind.annotation.*
import org.springframework.security.access.prepost.PreAuthorize
import jakarta.validation.Valid

@Controller
@RequestMapping("/transfers")
@Validated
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
        def accounts = accountService.getAllAccounts()
        def recentTransfers = transferService.transferRepository.findAll()
            .sort { it.transferDate }.reverse().take(20)

        model.addAttribute("accounts", accounts)
        model.addAttribute("transfers", recentTransfers)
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
     * API endpoint for bulk reconciliation with DOS prevention and idempotency support.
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
            idempotencyKey: request.idempotencyKey,
            reconciled: reconciled,
            failedCount: failed.size(),
            failures: failed
        ]
    }
}
