package com.trading.app.controller

import com.trading.app.entity.*
import com.trading.app.exception.InvalidTransactionException
import com.trading.app.service.*
import com.trading.app.util.InputValidator
import com.trading.app.dto.TransactionFilterCriteria
import com.trading.app.dto.TransactionEditForm
import com.trading.app.repository.TransactionRepository
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.validation.BindingResult
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.mvc.support.RedirectAttributes
import jakarta.servlet.http.HttpServletResponse
import jakarta.validation.Valid

import java.time.LocalDate
import java.time.LocalDateTime

@Controller
@RequestMapping("/transactions")
class TransactionController {

    private static final Logger log = LoggerFactory.getLogger(TransactionController.class)

    private final PartyService partyService
    private final ProductService productService
    private final TransactionService transactionService
    private final TransactionRepository transactionRepository
    private final CashPaymentService cashPaymentService
    private final AccountService accountService
    private final InputValidator inputValidator
    private final com.trading.app.util.TransactionValidator transactionValidator
    private final TransactionExportService exportService
    private final TransactionExportValidator exportValidator
    private final DocumentService documentService
    private final TransactionFilterService filterService

    TransactionController(PartyService partyService, ProductService productService, TransactionService transactionService, TransactionRepository transactionRepository, CashPaymentService cashPaymentService, AccountService accountService, InputValidator inputValidator, com.trading.app.util.TransactionValidator transactionValidator, TransactionExportService exportService, TransactionExportValidator exportValidator, DocumentService documentService, TransactionFilterService filterService) {
        this.partyService = partyService
        this.productService = productService
        this.transactionService = transactionService
        this.transactionRepository = transactionRepository
        this.cashPaymentService = cashPaymentService
        this.accountService = accountService
        this.inputValidator = inputValidator
        this.transactionValidator = transactionValidator
        this.exportService = exportService
        this.exportValidator = exportValidator
        this.documentService = documentService
        this.filterService = filterService
    }

    @GetMapping
    String transactions(Model model,
                        @RequestParam(name = "type", required = false) String type,
                        @RequestParam(name = "partyId", required = false) Long partyId,
                        @RequestParam(name = "fromDate", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromDate,
                        @RequestParam(name = "toDate", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toDate) {
        def all = transactionService.getAllTransactions()
        def criteria = new TransactionFilterCriteria(type: type, partyId: partyId, fromDate: fromDate, toDate: toDate)
        all = filterService.filter(all, criteria)
        model.addAttribute("transactions",   all)
        model.addAttribute("parties",        partyService.getAllParties())
        model.addAttribute("filterType",     type)
        model.addAttribute("filterPartyId",  partyId)
        model.addAttribute("filterFromDate", fromDate)
        model.addAttribute("filterToDate",   toDate)
        return "transactions"
    }

    @GetMapping("/export")
    void exportTransactions(@RequestParam(name = "type", required = false) String type,
                           @RequestParam(name = "partyId", required = false) Long partyId,
                           @RequestParam(name = "fromDate", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromDate,
                           @RequestParam(name = "toDate", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toDate,
                           @RequestParam(name = "format", required = false, defaultValue = "csv") String format,
                           @RequestParam(name = "includePayments", required = false, defaultValue = "false") Boolean includePayments,
                           HttpServletResponse response) {
        exportValidator.validateDateRange(fromDate, toDate)
        exportValidator.validateFormat(format)

        def all = transactionService.getAllTransactions()
        def criteria = new TransactionFilterCriteria(type: type, partyId: partyId, fromDate: fromDate, toDate: toDate)
        all = filterService.filter(all, criteria)

        String csv = includePayments ? exportService.exportPaymentDetailsAsCsv(all) : exportService.exportTransactionsAsCsv(all)
        String filename = "transactions-${LocalDate.now()}.csv"

        response.setContentType("text/csv")
        response.setHeader("Content-Disposition", "attachment; filename=\"${filename}\"")
        response.getWriter().write(csv)
    }

    @GetMapping("/new")
    String newTransactionForm(Model model,
                              @RequestParam(name = "partyId", required = false) Long partyId) {
        def parties  = partyService.getAllParties()
        def products = productService.getAllProducts()
        model.addAttribute("transaction",    new Transaction())
        model.addAttribute("parties",        parties)
        model.addAttribute("products",       products)
        model.addAttribute("accounts",       accountService.getAllAccounts())
        model.addAttribute("selectedPartyId", partyId)

        if (partyId) {
            def party = partyService.getById(partyId)
            if (party.type == PartyType.SUPPLIER) model.addAttribute("defaultType", "PURCHASE")
            if (party.type == PartyType.BUYER)    model.addAttribute("defaultType", "SALE")
        }
        return "transaction-form"
    }

    @PostMapping
    String createTransaction(@RequestParam("partyId") Long partyId,
                             @RequestParam("productId") Long productId,
                             @RequestParam("quantity") BigDecimal quantity,
                             @RequestParam("rate") BigDecimal rate,
                             @RequestParam(name = "type", required = false) String type,
                             @RequestParam(name = "paidAmount", required = false, defaultValue = "0") BigDecimal paidAmount,
                             @RequestParam(name = "initialAccountId", required = false) Long initialAccountId,
                             @RequestParam(name = "useAdvance", required = false, defaultValue = "false") Boolean useAdvance,
                             @RequestParam(name = "advanceAmount", required = false, defaultValue = "0") BigDecimal advanceAmount,
                             @RequestParam(name = "invoiceNumber", required = false) String invoiceNumber,
                             @RequestParam(name = "vehicleNumber", required = false) String vehicleNumber,
                             @RequestParam(name = "remarks", required = false) String remarks,
                             RedirectAttributes redirectAttributes) {
        inputValidator.validateId(partyId, "party")
        inputValidator.validateId(productId, "product")

        def partyEntity = partyService.getEntityById(partyId)
        def product = productService.getById(productId)

        String transactionType = type ?: (partyEntity.type == PartyType.SUPPLIER ? "PURCHASE" : "SALE")
        transactionValidator.validateTransactionType(transactionType)

        def transaction = new Transaction(
            party           : partyEntity,
            product         : product,
            quantity        : quantity,
            rate            : rate,
            transactionDate : LocalDateTime.now(),
            initialPayment  : paidAmount ?: 0.0,
            type            : transactionType,
            invoiceNumber   : invoiceNumber,
            vehicleNumber   : vehicleNumber,
            remarks         : remarks
        )

        inputValidator.validateTransaction(transaction)
        transactionValidator.validateInitialPayment(paidAmount, 0.0)
        transaction.calculateAmount()

        BigDecimal advance = 0.0
        if (useAdvance && advanceAmount && advanceAmount > 0) {
            transactionValidator.validateAdvanceAmount(partyEntity, transactionType, advanceAmount, transaction.amount, paidAmount)
            advance = advanceAmount
        } else {
            transactionValidator.validateInitialPayment(paidAmount, transaction.amount)
        }

        Long acctId = (paidAmount ?: 0.0G) > 0 ? (initialAccountId ?: accountService.getDefaultCashAccount().id) : null
        transactionService.createTransaction(transaction, advance, acctId)
        redirectAttributes.addFlashAttribute("success", "Transaction created successfully.")
        return "redirect:/transactions"
    }

    @GetMapping("/{id}/edit")
    String editTransactionForm(@PathVariable("id") Long id, Model model) {
        def transaction = transactionRepository.findById(id)
            .orElseThrow { new InvalidTransactionException("Transaction not found: $id") }
        def initialPayment = transaction.paymentHistory?.find { it.remarks == "Initial payment" }
        def initialAmount     = initialPayment?.amount ?: 0.0
        def initialAccountId  = initialPayment?.accountId
        def existingAdvance   = transaction.paymentHistory?.find { it.paymentMode == PaymentMode.ADVANCE }?.amount ?: 0.0
        def documents = documentService.getDocumentsForTransaction(id)

        // Populate form DTO with transaction data
        def form = new TransactionEditForm()
        form.partyId = transaction.party?.id
        form.productId = transaction.product?.id
        form.type = transaction.type.toString()
        form.quantity = transaction.quantity
        form.rate = transaction.rate
        form.transactionDate = transaction.transactionDate
        form.initialAmount = initialAmount
        form.advanceAmountEdit = existingAdvance
        form.useAdvanceEdit = existingAdvance > 0
        form.invoiceNumber = transaction.invoiceNumber
        form.vehicleNumber = transaction.vehicleNumber
        form.remarks = transaction.remarks
        form.notes = transaction.notes

        model.addAttribute("form",              form)
        model.addAttribute("transaction",       transaction)
        model.addAttribute("parties",           partyService.getAllParties())
        model.addAttribute("products",          productService.getAllProducts())
        model.addAttribute("accounts",          accountService.getAllAccounts())
        model.addAttribute("initialAmount",     initialAmount)
        model.addAttribute("initialAccountId",  initialAccountId)
        model.addAttribute("existingAdvanceUsed", existingAdvance)
        model.addAttribute("documents",         documents)
        return "transaction-edit-form"
    }

    @PostMapping("/{id}/edit")
    String updateTransaction(@PathVariable("id") Long id,
                             @ModelAttribute("form") @Valid TransactionEditForm form,
                             BindingResult result,
                             RedirectAttributes redirectAttributes) {
        inputValidator.validateId(id, "transaction")

        if (result.hasErrors()) {
            log.warn("Form validation failed for transaction edit id=${id}: ${result.allErrors}")
            redirectAttributes.addFlashAttribute("error", "Please fix the validation errors and try again")
            return "redirect:/transactions/${id}/edit"
        }

        inputValidator.validateId(form.partyId, "party")
        inputValidator.validateId(form.productId, "product")

        // Build transaction entity from form DTO
        def transactionDetails = new Transaction()
        transactionDetails.type = TransactionType.valueOf(form.type)
        transactionDetails.quantity = form.quantity
        transactionDetails.rate = form.rate
        transactionDetails.transactionDate = form.transactionDate
        transactionDetails.party = partyService.getEntityById(form.partyId)
        transactionDetails.product = productService.getById(form.productId)
        transactionDetails.invoiceNumber = form.invoiceNumber
        transactionDetails.vehicleNumber = form.vehicleNumber
        transactionDetails.remarks = form.remarks
        if (form.notes) {
            transactionDetails.notes = form.notes
            transactionDetails.notesUpdatedAt = new Date()
        }

        inputValidator.validateTransaction(transactionDetails)
        if (form.initialAmount != null) {
            inputValidator.validateAmount(form.initialAmount, true)
        }
        if (form.useAdvanceEdit && form.advanceAmountEdit) {
            inputValidator.validateAmount(form.advanceAmountEdit)
        }

        Long initialAccountId = (form.initialAmount != null && form.initialAmount > 0)
            ? accountService.getDefaultCashAccount().id : null
        transactionService.updateTransaction(
            id, transactionDetails, form.partyId, form.productId,
            form.initialAmount, form.useAdvanceEdit, form.advanceAmountEdit, initialAccountId
        )
        redirectAttributes.addFlashAttribute("success", "Transaction updated successfully!")
        return "redirect:/transactions"
    }

    @GetMapping("/{id}/add-payment")
    String addPaymentForm(@PathVariable("id") Long id, Model model) {
        def transaction = transactionService.getById(id)
        if (transaction.dueAmount > 0) {
            model.addAttribute("transaction", transaction)
            model.addAttribute("accounts",    accountService.getAllAccounts())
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
                      RedirectAttributes redirectAttributes) {
        inputValidator.validateId(id, "transaction")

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

        transactionService.addPaymentToTransaction(id, finalAmount, finalMode, referenceNumber ?: "", finalRemarks, finalAccountId)
        redirectAttributes.addFlashAttribute("success", "Payment added successfully.")
        return "redirect:/transactions"
    }

    @GetMapping("/{transactionId}/delete-payment/{paymentId}")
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
