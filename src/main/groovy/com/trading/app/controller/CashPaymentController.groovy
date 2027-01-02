package com.trading.app.controller

import com.trading.app.dto.CashPaymentForm
import com.trading.app.entity.account.Account
import com.trading.app.entity.account.AccountType
import com.trading.app.entity.ledger.CashPayment
import com.trading.app.entity.ledger.PaymentMode
import com.trading.app.entity.ledger.PaymentType
import com.trading.app.entity.party.Party
import com.trading.app.exception.ValidationException
import com.trading.app.service.AccountService
import com.trading.app.service.CashPaymentFactory
import com.trading.app.service.CashPaymentService
import com.trading.app.service.FirmSettingsService
import com.trading.app.service.PartyService
import com.trading.app.util.InputValidator
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.mvc.support.RedirectAttributes

import java.time.LocalDate

@Controller
class CashPaymentController {

    private static final Logger log = LoggerFactory.getLogger(CashPaymentController.class)

    private static final List<String> USER_PAYMENT_MODES = ['CASH', 'BANK_TRANSFER', 'ONLINE', 'CHEQUE']

    private final AccountService accountService
    private final CashPaymentService cashPaymentService
    private final PartyService partyService
    private final InputValidator inputValidator
    private final CashPaymentFactory cashPaymentFactory
    private final FirmSettingsService firmSettingsService

    CashPaymentController(AccountService accountService,
                          CashPaymentService cashPaymentService,
                          PartyService partyService,
                          InputValidator inputValidator,
                          CashPaymentFactory cashPaymentFactory,
                          FirmSettingsService firmSettingsService) {
        this.accountService = accountService
        this.cashPaymentService = cashPaymentService
        this.partyService = partyService
        this.inputValidator = inputValidator
        this.cashPaymentFactory = cashPaymentFactory
        this.firmSettingsService = firmSettingsService
    }

    @GetMapping("/cash-payments")
    String cashPayments(Model model, @RequestParam(name = "type", required = false) PaymentType type) {
        // An opening balance is no money that moved, so it stands only in the full list.
        model.addAttribute("payments", cashPaymentService.getAllCashPayments().findAll { type == null || (it.type == type && it.paymentMode != PaymentMode.OPENING) })
        model.addAttribute("moneyType", type?.name())
        return "cash-payments"
    }

    @GetMapping("/cash-payments/new")
    String newCashPaymentForm(Model model,
                              @RequestParam(name = "partyId", required = false) Long partyId,
                              @RequestParam(name = "type", required = false) PaymentType type) {
        model.addAttribute("moneyType",       type?.name())
        model.addAttribute("payment",         new CashPayment())
        model.addAttribute("parties",         partyService.getAllParties())
        model.addAttribute("accounts",        accountService.getAssetAccounts())
        model.addAttribute("selectedPartyId", partyId)
        accountService.findDefaultCashAccount().ifPresent { model.addAttribute("defaultAccountId", it.id) }
        model.addAttribute("defaultBankId", firmSettingsService.getSettings().defaultBankAccountId)
        return "cash-payment-form"
    }

    @PostMapping("/cash-payments")
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('FIRM_EDITOR')")
    String createCashPayment(@ModelAttribute CashPaymentForm form, RedirectAttributes flash) {
        log.info("Creating cash payment - partyId: {}, type: {}, amount: {}, paymentDate: {}, accountId: {}, description: {}",
            form.partyId, form.type, form.amount, form.paymentDate, form.accountId, form.description)

        LocalDate date = validate(form)
        Party party = partyService.getEntityById(form.partyId)
        Account account = accountService.getById(form.accountId)
        AccountType needed = form.paymentMode == 'CASH' ? AccountType.CASH : AccountType.BANK
        if (account.type in [AccountType.CASH, AccountType.BANK] && account.type != needed) {
            throw new ValidationException(needed == AccountType.CASH ? "Cash goes into or out of a cash account. Pick one, or change how it was paid."
                : "UPI, bank transfer and cheque go through a bank account. Pick one, or change how it was paid.")
        }
        cashPaymentService.createCashPaymentWithAdvanceUpdate(
            cashPaymentFactory.build(form, party, account, date), party)
        flash.addFlashAttribute("success", "Money ${form.type == 'PAID' ? 'paid' : 'received'}: saved.".toString())
        return "redirect:/cash-payments?type=${form.type == 'PAID' ? 'PAID' : 'RECEIVED'}"
    }

    /** NEW-J delete cash payment; posts a today-dated journal reversal (owner-approved 2026-12-30). */
    @PostMapping("/cash-payments/{id}/delete")
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('FIRM_ADMIN')")
    String deleteCashPayment(@org.springframework.web.bind.annotation.PathVariable("id") Long id,
                             RedirectAttributes flash) {
        try {
            inputValidator.validateId(id, "cash payment")
            cashPaymentService.deleteCashPayment(id)
            flash.addFlashAttribute("success", "Payment deleted. The account and the balance of the party are corrected.")
        } catch (com.trading.app.exception.DomainException | IllegalArgumentException | IllegalStateException e) {
            flash.addFlashAttribute("error", e.message)
        }
        return "redirect:/cash-payments"
    }

    private LocalDate validate(CashPaymentForm form) {
        inputValidator.validateId(form.partyId, "party")
        inputValidator.validatePaymentType(form.type)
        inputValidator.validatePaymentMode(form.paymentMode)
        // OPENING and ADVANCE are system-set: OPENING skips the party cap and moves no money.
        if (!(form.paymentMode in USER_PAYMENT_MODES)) {
            throw new ValidationException("Payment mode must be one of: ${USER_PAYMENT_MODES.join(', ')}")
        }
        inputValidator.validateRequired(form.description, "Description")
        inputValidator.validateId(form.accountId, "account")
        inputValidator.validateAmount(form.amount)
        LocalDate parsedDate = inputValidator.validateLocalDate(form.paymentDate)
        inputValidator.validateStringLength(form.description, "Description", 500)
        inputValidator.validateStringLength(form.remarks, "Remarks", 500)
        return parsedDate
    }
}
