package com.trading.app.controller

import com.trading.app.entity.account.AccountType
import com.trading.app.service.AccountService
import com.trading.app.service.TransactionService
import com.trading.app.util.InputValidator
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.servlet.mvc.support.RedirectAttributes

@Controller
@RequestMapping("/transactions")
class TransactionPaymentController {

    private final TransactionService transactionService
    private final AccountService accountService
    private final InputValidator inputValidator

    TransactionPaymentController(TransactionService transactionService, AccountService accountService, InputValidator inputValidator) {
        this.transactionService = transactionService
        this.accountService = accountService
        this.inputValidator = inputValidator
    }

    @GetMapping("/{id}/add-payment")
    String addPaymentForm(@PathVariable("id") Long id, Model model) {
        def transaction = transactionService.getById(id)
        if (transaction.dueAmount > 0) {
            model.addAttribute("transaction", transaction)
            model.addAttribute("accounts",    accountService.getAssetAccounts())
            try {
                model.addAttribute("defaultAccountId", accountService.getDefaultCashAccount().id)
            } catch (RuntimeException ignored) {
            }
            return "transaction-payment-form"
        }
        return "redirect:/transactions"
    }

    @PostMapping("/{id}/add-payment")
    String addPayment(@PathVariable("id") Long id,
                      @RequestParam("paymentAmount") BigDecimal paymentAmount,
                      @RequestParam(name = "referenceNumber", required = false) String referenceNumber,
                      @RequestParam(name = "remarks", required = false) String remarks,
                      @RequestParam(name = "useAdvancePayment", required = false, defaultValue = "false") Boolean useAdvancePayment,
                      @RequestParam(name = "advanceAmountPayment", required = false, defaultValue = "0") BigDecimal advanceAmountPayment,
                      @RequestParam(name = "accountId", required = false) Long accountId,
                      @RequestParam(name = "paymentDate", required = false) String paymentDate,
                      RedirectAttributes redirectAttributes) {
        inputValidator.validateId(id, "transaction")
        // validateLocalDate rejects malformed and future dates; blank means today.
        java.time.LocalDate date = paymentDate?.trim() ? inputValidator.validateLocalDate(paymentDate) : java.time.LocalDate.now()

        def transaction = transactionService.getById(id)
        String derivedMode = "CASH"
        if (!useAdvancePayment && accountId != null) {
            def acct = accountService.getById(accountId)
            derivedMode = (acct.type == AccountType.CASH) ? "CASH" : "BANK_TRANSFER"
        }

        BigDecimal finalAmount = useAdvancePayment ? advanceAmountPayment : paymentAmount
        String     finalMode   = useAdvancePayment ? "ADVANCE"            : derivedMode
        String     finalRemarks = useAdvancePayment ? "Paid from advance balance" : (remarks ?: "Additional payment")
        Long       finalAccountId = useAdvancePayment ? null : accountId

        inputValidator.validateAmount(finalAmount)
        inputValidator.validateStringLength(finalRemarks, "Remarks", 500)

        transactionService.addPaymentToTransaction(id, finalAmount, finalMode, referenceNumber ?: "", finalRemarks, finalAccountId, date)
        redirectAttributes.addFlashAttribute("success", "Payment added successfully.")
        return "redirect:/transactions"
    }

    @PostMapping("/{transactionId}/delete-payment/{paymentId}")
    String deletePayment(@PathVariable("transactionId") Long transactionId,
                         @PathVariable("paymentId") Long paymentId,
                         RedirectAttributes redirectAttributes) {
        inputValidator.validateId(transactionId, "transaction")
        inputValidator.validateId(paymentId, "payment")
        transactionService.deletePayment(transactionId, paymentId)
        redirectAttributes.addFlashAttribute("success", "Payment deleted successfully.")
        return "redirect:/transactions/${transactionId}/edit"
    }

    @PostMapping("/{id}/clear-payments")
    String clearAllPayments(@PathVariable("id") Long id, RedirectAttributes redirectAttributes) {
        inputValidator.validateId(id, "transaction")
        transactionService.clearAllPayments(id)
        redirectAttributes.addFlashAttribute("success", "All payments cleared successfully.")
        return "redirect:/transactions/${id}/edit"
    }
}
