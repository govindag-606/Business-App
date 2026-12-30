package com.trading.app.controller

import com.trading.app.entity.account.AccountType
import com.trading.app.exception.ValidationException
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

    // PaymentMode values a user may pick; OPENING and ADVANCE are set by the system.
    private static final Set<String> PAYMENT_MODES = ["CASH", "BANK_TRANSFER", "ONLINE", "CHEQUE"].asImmutable()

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
                      @RequestParam(name = "paymentMode", required = false) String paymentMode,
                      @RequestParam(name = "accountId", required = false) Long accountId,
                      @RequestParam(name = "paymentDate", required = false) String paymentDate,
                      RedirectAttributes redirectAttributes) {
        inputValidator.validateId(id, "transaction")
        // validateLocalDate rejects malformed and future dates; blank means today.
        java.time.LocalDate date = paymentDate?.trim() ? inputValidator.validateLocalDate(paymentDate) : java.time.LocalDate.now()

        def transaction = transactionService.getById(id)
        Long selectedAccountId = null
        if (!useAdvancePayment) {
            inputValidator.validatePaymentMode(paymentMode)
            if (!PAYMENT_MODES.contains(paymentMode))
                throw new ValidationException("Invalid payment mode.")
            if (paymentMode == "CASH") {
                selectedAccountId = accountService.getDefaultCashAccount().id
            } else {
                if (accountId == null || accountService.getById(accountId).type != AccountType.BANK)
                    throw new ValidationException("Select a bank account for non-cash payments.")
                selectedAccountId = accountId
            }
        }

        BigDecimal finalAmount = useAdvancePayment ? advanceAmountPayment : paymentAmount
        String     finalMode   = useAdvancePayment ? "ADVANCE"            : paymentMode
        String     finalRemarks = useAdvancePayment ? "Paid from advance balance" : (remarks ?: "Additional payment")
        Long       finalAccountId = selectedAccountId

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
