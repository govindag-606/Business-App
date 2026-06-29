package com.trading.app.controller

import com.trading.app.exception.ValidationException
import com.trading.app.entity.*
import com.trading.app.service.*
import com.trading.app.util.InputValidator
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.mvc.support.RedirectAttributes

import java.time.LocalDate

@Controller
class FinancialController {

    private static final Logger log = LoggerFactory.getLogger(FinancialController.class)

    private final AccountService accountService
    private final ExpenseService expenseService
    private final CashPaymentService cashPaymentService
    private final PartyService partyService
    private final ReportService reportService
    private final InputValidator inputValidator

    FinancialController(AccountService accountService, ExpenseService expenseService, CashPaymentService cashPaymentService, PartyService partyService, ReportService reportService, InputValidator inputValidator) {
        this.accountService = accountService
        this.expenseService = expenseService
        this.cashPaymentService = cashPaymentService
        this.partyService = partyService
        this.reportService = reportService
        this.inputValidator = inputValidator
    }

    // ─── ACCOUNTS ────────────────────────────────────────────────────────────

    @GetMapping("/accounts")
    String accounts(Model model) {
        model.addAttribute("summary", accountService.getBalanceSummary())
        return "accounts"
    }

    @GetMapping("/accounts/new")
    String newAccountForm(Model model) {
        def hasCashAccount = accountService.getAllAccounts().any { it.type == AccountType.CASH }
        model.addAttribute("account", new Account())
        model.addAttribute("hasCashAccount", hasCashAccount)
        model.addAttribute("isEditing", false)
        model.addAttribute("editingCashAccount", false)
        return "account-form"
    }

    @PostMapping("/accounts")
    String createAccount(@ModelAttribute("account") Account account,
                         RedirectAttributes redirectAttributes) {
        try {
            inputValidator.validateAccount(account)
            accountService.createAccount(account)
            redirectAttributes.addFlashAttribute("success", "Account created successfully.")
        } catch (RuntimeException e) {
            log.error("Error creating account: {}", e.message)
            redirectAttributes.addFlashAttribute("error", e.message)
        } catch (Exception e) {
            log.error("Unexpected error creating account: ", e)
            redirectAttributes.addFlashAttribute("error", "An unexpected error occurred. Please try again.")
        }
        return "redirect:/accounts"
    }

    @GetMapping("/accounts/{id}/edit")
    String editAccountForm(@PathVariable("id") Long id, Model model) {
        def account = accountService.getById(id)
        def hasCashAccount = accountService.getAllAccounts().any { it.type == AccountType.CASH }
        model.addAttribute("account", account)
        model.addAttribute("hasCashAccount", hasCashAccount)
        model.addAttribute("isEditing", true)
        model.addAttribute("editingCashAccount", account.type == AccountType.CASH)
        return "account-form"
    }

    @PostMapping("/accounts/{id}")
    String updateAccount(@PathVariable("id") Long id,
                         @ModelAttribute("details") Account details,
                         RedirectAttributes redirectAttributes) {
        try {
            inputValidator.validateId(id, "account")
            inputValidator.validateAccount(details)
            accountService.updateAccount(id, details)
            redirectAttributes.addFlashAttribute("success", "Account updated successfully.")
        } catch (RuntimeException e) {
            log.error("Error updating account {}: {}", id, e.message)
            redirectAttributes.addFlashAttribute("error", e.message)
        } catch (Exception e) {
            log.error("Unexpected error updating account {}: ", id, e)
            redirectAttributes.addFlashAttribute("error", "An unexpected error occurred. Please try again.")
        }
        return "redirect:/accounts"
    }

    // ─── EXPENSES ────────────────────────────────────────────────────────────

    @GetMapping("/expenses")
    String expenses(Model model) {
        def all = expenseService.getAllExpenses()
        model.addAttribute("expenses",      all)
        model.addAttribute("totalExpenses", all.sum { it.amount } ?: 0.0)
        return "expenses"
    }

    @GetMapping("/expenses/new")
    String newExpenseForm(Model model) {
        model.addAttribute("accounts", accountService.getAllAccounts())
        return "expense-form"
    }

    @PostMapping("/expenses")
    String createExpense(@RequestParam("expenseDate") String expenseDate,
                         @RequestParam("amount") BigDecimal amount,
                         @RequestParam("category") String category,
                         @RequestParam("description") String description,
                         @RequestParam(name = "paidTo", required = false) String paidTo,
                         @RequestParam("accountId") Long accountId,
                         RedirectAttributes redirectAttributes) {
        try {
            inputValidator.validateRequired(category, "Expense category")
            inputValidator.validateRequired(description, "Description")
            inputValidator.validateId(accountId, "account")

            inputValidator.validateAmount(amount)
            LocalDate parsedDate = inputValidator.validateLocalDate(expenseDate)
            inputValidator.validateStringLength(category, "Category", 100)
            inputValidator.validateStringLength(description, "Description", 500)
            inputValidator.validateStringLength(paidTo, "Paid to", 255)

            ExpenseCategory parsedCategory
            try {
                parsedCategory = ExpenseCategory.valueOf(category)
            } catch (IllegalArgumentException ignored) {
                throw new ValidationException("Invalid expense category: ${category}")
            }

            def expense = new Expense(
                expenseDate : parsedDate,
                amount      : amount,
                category    : parsedCategory,
                description : description,
                paidTo      : paidTo,
                account     : accountService.getById(accountId)
            )
            expenseService.createExpense(expense)
            redirectAttributes.addFlashAttribute("success", "Expense recorded successfully.")
        } catch (RuntimeException e) {
            log.error("Error creating expense: {}", e.message)
            redirectAttributes.addFlashAttribute("error", e.message)
            return "redirect:/expenses/new"
        } catch (Exception e) {
            log.error("Unexpected error creating expense: ", e)
            redirectAttributes.addFlashAttribute("error", "An unexpected error occurred. Please try again.")
            return "redirect:/expenses/new"
        }
        return "redirect:/expenses"
    }

    @GetMapping("/expenses/{id}/delete")
    String deleteExpense(@PathVariable("id") Long id, RedirectAttributes redirectAttributes) {
        try {
            inputValidator.validateId(id, "expense")
            expenseService.deleteExpense(id)
            redirectAttributes.addFlashAttribute("success", "Expense deleted successfully.")
        } catch (RuntimeException e) {
            log.error("Error deleting expense {}: {}", id, e.message)
            redirectAttributes.addFlashAttribute("error", e.message)
        } catch (Exception e) {
            log.error("Unexpected error deleting expense {}: ", id, e)
            redirectAttributes.addFlashAttribute("error", "An unexpected error occurred. Please try again.")
        }
        return "redirect:/expenses"
    }

    // ─── CASH PAYMENTS ───────────────────────────────────────────────────────

    @GetMapping("/cash-payments")
    String cashPayments(Model model) {
        model.addAttribute("payments", cashPaymentService.getAllCashPayments())
        return "cash-payments"
    }

    @GetMapping("/cash-payments/new")
    String newCashPaymentForm(Model model,
                              @RequestParam(name = "partyId", required = false) Long partyId) {
        model.addAttribute("payment",         new CashPayment())
        model.addAttribute("parties",         partyService.getAllParties())
        model.addAttribute("accounts",        accountService.getAllAccounts())
        model.addAttribute("selectedPartyId", partyId)
        try {
            model.addAttribute("defaultAccountId", accountService.getDefaultCashAccount().id)
        } catch (RuntimeException ignored) {
        }
        return "cash-payment-form"
    }

    @PostMapping("/cash-payments")
    String createCashPayment(@RequestParam("partyId") Long partyId,
                             @RequestParam("type") String type,
                             @RequestParam("amount") BigDecimal amount,
                             @RequestParam("paymentDate") String paymentDate,
                             @RequestParam("description") String description,
                             @RequestParam(name = "referenceNumber", required = false) String referenceNumber,
                             @RequestParam(name = "remarks", required = false) String remarks,
                             @RequestParam(name = "accountId", required = false) Long accountId,
                             RedirectAttributes redirectAttributes) {
        try {
            log.info("Creating cash payment - partyId: {}, type: {}, amount: {}, paymentDate: {}, accountId: {}, description: {}",
                partyId, type, amount, paymentDate, accountId, description)

            inputValidator.validateId(partyId, "party")
            inputValidator.validatePaymentType(type)
            inputValidator.validateRequired(description, "Description")
            inputValidator.validateId(accountId, "account")

            inputValidator.validateAmount(amount)
            LocalDate parsedDate = inputValidator.validateLocalDate(paymentDate)
            inputValidator.validateStringLength(description, "Description", 500)
            inputValidator.validateStringLength(remarks, "Remarks", 500)

            log.debug("All validations passed for cash payment")

            def partyEntity = partyService.getEntityById(partyId)
            def accountEntity = accountService.getById(accountId)
            PaymentMode derivedMode = (accountEntity.type == AccountType.CASH)
                ? PaymentMode.CASH
                : PaymentMode.BANK_TRANSFER
            def payment = new CashPayment(
                party          : partyEntity,
                type           : PaymentType.valueOf(type),
                amount         : amount,
                paymentDate    : parsedDate,
                paymentMode    : derivedMode,
                description    : description,
                referenceNumber: referenceNumber,
                remarks        : remarks,
                account        : accountEntity
            )
            cashPaymentService.createCashPaymentWithAdvanceUpdate(payment, partyEntity)
            redirectAttributes.addFlashAttribute("success", "Cash payment created successfully.")
        } catch (RuntimeException e) {
            log.error("Error creating cash payment: {}", e.message)
            Throwable rootCause = e.cause
            while (rootCause?.cause != null) {
                rootCause = rootCause.cause
            }
            if (rootCause != null && rootCause != e) {
                log.error("Root cause: {}", rootCause.message)
                log.error("Root cause class: {}", rootCause.class.simpleName)
            }
            log.error("Full stack trace:", e)
            redirectAttributes.addFlashAttribute("error", e.message)
            return "redirect:/cash-payments/new"
        } catch (Exception e) {
            log.error("Unexpected error creating cash payment: ", e)
            redirectAttributes.addFlashAttribute("error", "An unexpected error occurred. Please try again.")
            return "redirect:/cash-payments/new"
        }
        return "redirect:/cash-payments"
    }

    // ─── DAILY LEDGER ────────────────────────────────────────────────────────

    @GetMapping("/daily-ledger")
    String dailyLedger(@RequestParam(name = "fromDate", required = false) String fromDate,
                       @RequestParam(name = "toDate", required = false) String toDate,
                       Model model) {
        try {
            LocalDate from = fromDate ? inputValidator.validateLocalDate(fromDate) : LocalDate.now()
            LocalDate to   = toDate   ? inputValidator.validateLocalDate(toDate)   : LocalDate.now()
            if (from.isAfter(to)) {
                throw new ValidationException("From date cannot be after To date")
            }
            model.addAttribute("ledger", reportService.getDailyLedger(from, to))
        } catch (RuntimeException e) {
            log.error("Error retrieving daily ledger: {}", e.message)
            model.addAttribute("error", e.message)
            model.addAttribute("ledger", [:])
        } catch (Exception e) {
            log.error("Unexpected error retrieving daily ledger: ", e)
            model.addAttribute("error", "An unexpected error occurred while retrieving the ledger.")
            model.addAttribute("ledger", [:])
        }
        return "daily-ledger"
    }

    @GetMapping("/daily-ledger/export")
    @ResponseBody
    ResponseEntity<String> exportDailyLedger(@RequestParam(name = "fromDate", required = false) String fromDate,
                                             @RequestParam(name = "toDate", required = false) String toDate) {
        try {
            LocalDate from = fromDate ? inputValidator.validateLocalDate(fromDate) : LocalDate.now()
            LocalDate to   = toDate   ? inputValidator.validateLocalDate(toDate)   : LocalDate.now()
            if (from.isAfter(to)) {
                throw new ValidationException("From date cannot be after To date")
            }
            def ledger = reportService.getDailyLedger(from, to)

            def sb = new StringBuilder()
            sb.append("Type,Date,Party,Product,Quantity,Amount\n")
            ledger.purchases?.each { p ->
                sb.append("PURCHASE,${p.transactionDate},${p.party?.name ?: ''},${p.product?.name ?: ''},${p.quantity},${p.amount}\n")
            }
            ledger.sales?.each { s ->
                sb.append("SALE,${s.transactionDate},${s.party?.name ?: ''},${s.product?.name ?: ''},${s.quantity},${s.amount}\n")
            }

            def headers = new HttpHeaders()
            headers.set("Content-Disposition", "attachment; filename=\"ledger-${from}-to-${to}.csv\"")
            headers.set("Content-Type", "text/csv")
            return ResponseEntity.ok().headers(headers).body(sb.toString())
        } catch (RuntimeException e) {
            log.error("Error exporting daily ledger: {}", e.message)
            return ResponseEntity.badRequest().body("Error exporting ledger: ${e.message}")
        } catch (Exception e) {
            log.error("Unexpected error exporting daily ledger: ", e)
            return ResponseEntity.internalServerError().body("An unexpected error occurred while exporting the ledger.")
        }
    }
}
