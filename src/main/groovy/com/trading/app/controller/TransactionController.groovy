package com.trading.app.controller

import com.trading.app.entity.*
import com.trading.app.entity.party.*
import com.trading.app.entity.ledger.*
import com.trading.app.exception.InvalidTransactionException
import com.trading.app.service.*
import com.trading.app.util.InputValidator
import com.trading.app.dto.TransactionFilterCriteria
import com.trading.app.dto.TransactionEditForm
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.validation.BindingResult
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.mvc.support.RedirectAttributes
import org.springframework.transaction.annotation.Transactional
import jakarta.validation.Valid
import org.xhtmlrenderer.pdf.ITextRenderer
import jakarta.servlet.http.HttpServletResponse

import java.time.LocalDate
import java.time.LocalDateTime

@Controller
@RequestMapping("/transactions")
class TransactionController {

    private static final Logger log = LoggerFactory.getLogger(TransactionController.class)

    private final PartyService partyService
    private final ProductService productService
    private final TransactionService transactionService
    private final AccountService accountService
    private final InputValidator inputValidator
    private final com.trading.app.service.TransactionValidator transactionValidator
    private final DocumentService documentService
    private final TransactionFilterService filterService

    TransactionController(PartyService partyService, ProductService productService, TransactionService transactionService, AccountService accountService, InputValidator inputValidator, com.trading.app.service.TransactionValidator transactionValidator, DocumentService documentService, TransactionFilterService filterService) {
        this.partyService = partyService
        this.productService = productService
        this.transactionService = transactionService
        this.accountService = accountService
        this.inputValidator = inputValidator
        this.transactionValidator = transactionValidator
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
    @Transactional(readOnly = true)
    String editTransactionForm(@PathVariable("id") Long id, Model model) {
        def transaction = transactionService.findById(id)
        if (transaction == null) throw new InvalidTransactionException("Transaction not found: $id")
        def initialPayment = transaction.paymentHistory?.find { it.remarks == TransactionService.INITIAL_PAYMENT_REMARK }
        def initialAmount     = initialPayment?.amount ?: 0.0
        def initialAccountId  = initialPayment?.account?.id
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
        form.initialAccountId = initialAccountId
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

        // Date isn't editable from the form — reuse the existing transaction's date.
        def existing = transactionService.findById(id)
        if (existing == null) throw new InvalidTransactionException("Transaction not found: $id")

        // Build transaction entity from form DTO
        def transactionDetails = new Transaction()
        transactionDetails.type = TransactionType.valueOf(form.type)
        transactionDetails.quantity = form.quantity
        transactionDetails.rate = form.rate
        transactionDetails.transactionDate = form.transactionDate ?: existing.transactionDate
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
            ? (form.initialAccountId ?: accountService.getDefaultCashAccount().id)
            : null
        transactionService.updateTransaction(
            id, transactionDetails, form.partyId, form.productId,
            form.initialAmount, form.useAdvanceEdit, form.advanceAmountEdit, initialAccountId
        )
        redirectAttributes.addFlashAttribute("success", "Transaction updated successfully!")
        return "redirect:/transactions"
    }

    @GetMapping("/{id}/invoice")
    String viewInvoice(@PathVariable("id") Long id, Model model) {
        def transaction = transactionService.getById(id)
        def party = partyService.getById(transaction.partyId)
        def product = productService.getById(transaction.productId)

        // Precompute all formatted values to avoid complex Thymeleaf expressions
        def gstRate = product.gstRate ?: 18.0G
        def taxAmount = transaction.amount * gstRate / 100
        def totalAmount = transaction.amount + taxAmount

        model.addAttribute("transaction", transaction)
        model.addAttribute("party", party)
        model.addAttribute("product", product)
        model.addAttribute("invoice", [
            unitPriceFormatted: String.format("%.2f", transaction.rate),
            quantityFormatted: String.format("%.0f", transaction.quantity),
            amountFormatted: String.format("%.2f", transaction.amount),
            gstRate: gstRate,
            gstRateFormatted: String.format("%.1f", gstRate),
            taxAmount: taxAmount,
            taxAmountFormatted: String.format("%.2f", taxAmount),
            totalAmount: totalAmount,
            totalAmountFormatted: String.format("%.2f", totalAmount),
            cgstRate: gstRate / 2,
            cgstRateFormatted: String.format("%.1f", gstRate / 2),
            cgstAmount: transaction.amount * gstRate / 200,
            cgstAmountFormatted: String.format("%.2f", transaction.amount * gstRate / 200),
            sgstAmount: transaction.amount * gstRate / 200,
            sgstAmountFormatted: String.format("%.2f", transaction.amount * gstRate / 200)
        ])
        return "invoice"
    }

    @GetMapping("/{id}/invoice/pdf")
    void downloadInvoicePdf(@PathVariable("id") Long id, HttpServletResponse response) {
        try {
            def transaction = transactionService.getById(id)
            def party = partyService.getById(transaction.partyId)
            def product = productService.getById(transaction.productId)

            // Precompute values with null-safety
            def gstRate = product?.gstRate ?: 18.0G
            def taxAmount = (transaction.amount ?: 0.0G) * gstRate / 100
            def totalAmount = (transaction.amount ?: 0.0G) + taxAmount

            String htmlContent = """<!DOCTYPE html>
<html>
<head><meta charset="UTF-8"><style>
body { font-family: Arial, sans-serif; font-size: 11px; margin: 20px; }
.header { text-align: center; font-size: 16px; font-weight: bold; margin-bottom: 20px; }
table { width: 100%; border-collapse: collapse; margin-bottom: 15px; }
table.info tr td { padding: 4px; border: 1px solid #ccc; }
table.items thead tr { background-color: #f0f0f0; }
table.items th, table.items td { border: 1px solid #000; padding: 6px; text-align: left; }
table.items .text-right { text-align: right; }
.summary { margin-left: 50%; margin-top: 15px; }
.summary-row { display: flex; justify-content: space-between; padding: 4px 0; border-bottom: 1px solid #ddd; }
.summary-row.total { font-weight: bold; border-top: 2px solid #000; border-bottom: 2px solid #000; }
</style></head>
<body>
<div class="header">TAX INVOICE</div>
<table class="info">
<tr><td width="50%"><strong>Invoice #:</strong> ${transaction.id}</td><td width="50%"><strong>Date:</strong> ${transaction.transactionDate}</td></tr>
<tr><td colspan="2"><strong>Bill To:</strong> ${party?.name ?: 'N/A'} | <strong>Address:</strong> ${party?.address ?: 'N/A'}</td></tr>
</table>
<table class="items">
<thead><tr><th width="5%">#</th><th width="35%">Item</th><th width="15%">Qty</th><th width="15%" class="text-right">Rate</th><th width="20%" class="text-right">Amount</th></tr></thead>
<tbody>
<tr><td>1</td><td>${product?.name ?: 'N/A'} (${product?.grade ?: ''})</td><td>${String.format("%.0f", transaction.quantity ?: 0)} ${product?.unit ?: ''}</td><td class="text-right">₹${String.format("%.2f", transaction.rate ?: 0)}</td><td class="text-right">₹${String.format("%.2f", transaction.amount ?: 0)}</td></tr>
</tbody>
</table>
<div class="summary">
<div class="summary-row"><span>Taxable Amount</span><span>₹${String.format("%.2f", transaction.amount ?: 0)}</span></div>
<div class="summary-row"><span>Tax (${String.format("%.1f", gstRate)}%)</span><span>₹${String.format("%.2f", taxAmount)}</span></div>
<div class="summary-row total"><span>Total</span><span>₹${String.format("%.2f", totalAmount)}</span></div>
</div>
</body>
</html>"""

            response.setContentType("application/pdf")
            response.setHeader("Content-Disposition", "attachment; filename=invoice-${transaction.id}.pdf")

            ITextRenderer renderer = new ITextRenderer()
            renderer.setDocumentFromString(htmlContent)
            renderer.layout()
            renderer.createPDF(response.getOutputStream())
        } catch (Exception e) {
            log.error("Error generating PDF invoice", e)
            response.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "Error generating PDF")
        }
    }

}
