package com.trading.app.controller

import com.trading.app.entity.*
import com.trading.app.entity.party.*
import com.trading.app.entity.ledger.*
import com.trading.app.exception.InvalidTransactionException
import com.trading.app.exception.ValidationException
import com.trading.app.service.*
import com.trading.app.util.InputValidator
import com.trading.app.dto.TransactionFilterCriteria
import com.trading.app.dto.TransactionEditForm
import com.trading.app.dto.BaseTransactionForm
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

import java.time.LocalDate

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
    private final FirmSettingsService firmSettingsService
    private final FinancialYearService financialYearService
    private final InvoiceSequenceService invoiceSequenceService
    private final com.trading.app.repository.SavedAddressRepository savedAddressRepository

    TransactionController(PartyService partyService, ProductService productService, TransactionService transactionService, AccountService accountService, InputValidator inputValidator, com.trading.app.service.TransactionValidator transactionValidator, DocumentService documentService, TransactionFilterService filterService, FirmSettingsService firmSettingsService, FinancialYearService financialYearService, InvoiceSequenceService invoiceSequenceService, com.trading.app.repository.SavedAddressRepository savedAddressRepository) {
        this.partyService = partyService
        this.productService = productService
        this.transactionService = transactionService
        this.accountService = accountService
        this.inputValidator = inputValidator
        this.transactionValidator = transactionValidator
        this.documentService = documentService
        this.filterService = filterService
        this.firmSettingsService = firmSettingsService
        this.financialYearService = financialYearService
        this.invoiceSequenceService = invoiceSequenceService
        this.savedAddressRepository = savedAddressRepository
    }

    @GetMapping
    String transactions(Model model,
                        @RequestParam(name = "type", required = false) String type,
                        @RequestParam(name = "partyId", required = false) Long partyId,
                        @RequestParam(name = "fromDate", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromDate,
                        @RequestParam(name = "toDate", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toDate,
                        @RequestParam(name = "financialYear", required = false) String financialYear) {
        inputValidator.validateStringLength(financialYear, "Financial year", 10)
        def all = transactionService.getAllTransactions()
        model.addAttribute("financialYears", all*.financialYear.findAll().unique().sort().reverse())
        def criteria = new TransactionFilterCriteria(type: type, partyId: partyId, fromDate: fromDate, toDate: toDate, financialYear: financialYear)
        all = filterService.filter(all, criteria)
        model.addAttribute("transactions",   all)
        model.addAttribute("parties",        partyService.getAllParties())
        model.addAttribute("filterType",     type)
        model.addAttribute("filterPartyId",  partyId)
        model.addAttribute("filterFromDate", fromDate)
        model.addAttribute("filterToDate",   toDate)
        model.addAttribute("filterFinancialYear", financialYear)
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
        model.addAttribute("accounts",       accountService.getAssetAccounts())
        model.addAttribute("selectedPartyId", partyId)
        model.addAttribute("savedAddresses", savedAddressRepository.findAllByOrderByLabelAsc())

        // Preview the invoice number this transaction will receive (FY/seq).
        // Note: concurrent creates may bump the actual value by 1-2; this is a hint, not a guarantee.
        def previewFy = financialYearService.calculateFinancialYear(LocalDate.now())
        model.addAttribute("invoiceSequencePreview", "${previewFy}/${invoiceSequenceService.peekNextForFinancialYear(previewFy)}")

        if (partyId) {
            def party = partyService.getById(partyId)
            if (party.type == PartyType.SUPPLIER) model.addAttribute("defaultType", "PURCHASE")
            if (party.type == PartyType.BUYER)    model.addAttribute("defaultType", "SALE")
        }
        return "transaction-form"
    }

    @PostMapping
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('FIRM_EDITOR')")
    String createTransaction(@RequestParam(name = "partyId", required = false) Long partyId,
                             @RequestParam("productId") Long productId,
                             @RequestParam("quantity") BigDecimal quantity,
                             @RequestParam("rate") BigDecimal rate,
                             @RequestParam(name = "discountAmount", required = false, defaultValue = "0") BigDecimal discountAmount,
                             @RequestParam(name = "type", required = false) String type,
                             @RequestParam(name = "amountReceivedNow", required = false) BigDecimal amountReceivedNow,
                             @RequestParam(name = "paymentSource", required = false) String paymentSource,
                             @RequestParam(name = "invoiceNumber", required = false) String invoiceNumber,
                             @RequestParam(name = "vehicleNumber", required = false) String vehicleNumber,
                             @RequestParam(name = "remarks", required = false) String remarks,
                             @RequestParam(name = "shippingAddress", required = false) String shippingAddress,
                             @RequestParam(name = "dispatchFrom", required = false) String dispatchFrom,
                             @RequestParam(name = "transactionDate", required = false) String transactionDate,
                             @RequestParam(name = "paymentTerms", required = false) String paymentTerms,
                             @RequestParam(name = "dueDate", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dueDate,
                             @RequestParam(name = "ewayBillNumber", required = false) String ewayBillNumber,
                             @RequestParam(name = "customerName", required = false) String customerName,
                             @RequestParam(name = "customerPhone", required = false) String customerPhone,
                             @RequestParam(name = "billFile", required = false) org.springframework.web.multipart.MultipartFile billFile,
                             @RequestParam(name = "files", required = false) org.springframework.web.multipart.MultipartFile[] files,
                             @RequestParam(name = "docNotes", required = false) String docNotes,
                             @RequestParam(name = "docCategory", required = false) String docCategory,
                             RedirectAttributes redirectAttributes) {
        inputValidator.validateId(productId, "product")

        // Walk-in path: no partyId chosen → use the firm's internal walk-in party, require typed
        // customerName. Regular path: partyId required, customerName is a snapshot of party.name.
        def partyEntity
        String resolvedCustomerName
        if (partyId == null) {
            if (!customerName?.trim())
                throw new ValidationException("Pick an existing party or type a walk-in customer name.")
            partyEntity = partyService.getWalkInParty()
            resolvedCustomerName = customerName.trim()
        } else {
            inputValidator.validateId(partyId, "party")
            partyEntity = partyService.getEntityById(partyId)
            resolvedCustomerName = partyEntity.name
        }
        def product = productService.getById(productId)

        String transactionType = type ?: (partyEntity.type == PartyType.SUPPLIER ? "PURCHASE" : "SALE")
        transactionValidator.validateTransactionType(transactionType)

        // validateLocalDate rejects malformed and future dates; blank means today.
        LocalDate date = transactionDate?.trim() ? inputValidator.validateLocalDate(transactionDate) : LocalDate.now()
        String fy = financialYearService.calculateFinancialYear(date)
        if (financialYearService.getClosedFinancialYears().contains(fy))
            throw new ValidationException("Transaction date ${date} falls in closed financial year ${fy}.")

        def payment = new BaseTransactionForm(amountReceivedNow: amountReceivedNow, paymentSource: paymentSource)
        payment.applyPaymentSource()
        BigDecimal paidAmount = payment.initialAmount

        def transaction = new Transaction(
            party           : partyEntity,
            product         : product,
            quantity        : quantity,
            rate            : rate,
            discountAmount  : discountAmount ?: 0.0G,
            transactionDate : date.atStartOfDay(),
            paymentTerms    : paymentTerms?.trim() ?: null,
            dueDate         : dueDate,
            ewayBillNumber  : ewayBillNumber?.trim() ?: null,
            initialPayment  : paidAmount ?: 0.0,
            type            : transactionType,
            invoiceNumber   : invoiceNumber,
            vehicleNumber   : vehicleNumber,
            remarks         : remarks,
            shippingAddress : shippingAddress?.trim() ?: null,
            dispatchFrom    : dispatchFrom?.trim() ?: null,
            customerName    : resolvedCustomerName,
            customerPhone   : partyEntity.isWalkIn ? (customerPhone?.trim() ?: null) : null
        )

        autoSaveAddress(shippingAddress)
        autoSaveAddress(dispatchFrom)

        inputValidator.validateTransaction(transaction)
        validateInvoiceTerms(transaction)
        transactionValidator.validateInitialPayment(paidAmount, 0.0)
        transaction.applyProductGst()
        transaction.calculateAmount()

        BigDecimal advance = 0.0
        if (payment.useAdvance) {
            transactionValidator.validateAdvanceAmount(partyEntity, transactionType, payment.advanceAmount, transaction.amount, paidAmount)
            advance = payment.advanceAmount
        } else {
            transactionValidator.validateInitialPayment(paidAmount, transaction.amount)
        }

        Long acctId = (paidAmount ?: 0.0G) > 0 ? (payment.initialAccountId ?: accountService.getDefaultCashAccount().id) : null
        // ponytail: must use returned managed entity — @Version=0L default makes Spring Data treat the
        // passed-in instance as non-new, so save() goes through merge() and leaves the passed-in id null.
        def created = transactionService.createTransaction(transaction, advance, acctId)

        // Primary bill (0 or 1) — becomes what View Invoice serves.
        if (billFile && !billFile.empty) {
            try {
                documentService.uploadDocument(billFile, null, created.id, docNotes?.trim() ?: null,
                                               com.trading.app.entity.DocumentKind.PRIMARY_BILL, null)
            } catch (Exception e) {
                log.warn("Failed to save bill for transaction {}: {}", created.id, e.message)
                redirectAttributes.addFlashAttribute("warning", "Transaction saved, but the bill could not be attached. You can add it again from the transaction.")
            }
        }
        // Supporting documents (0..N) — transport, e-way, clearance, etc.
        if (files) {
            files.each { file ->
                if (file && !file.empty) {
                    try {
                        documentService.uploadDocument(file, null, created.id, docNotes?.trim() ?: null,
                                                       com.trading.app.entity.DocumentKind.SUPPORTING, docCategory?.trim() ?: null)
                    } catch (Exception e) {
                        log.warn("Failed to save document '{}' for transaction {}: {}", file.originalFilename, created.id, e.message)
                        redirectAttributes.addFlashAttribute("warning", "Transaction saved, but one or more documents could not be attached. You can add them again from the transaction.")
                    }
                }
            }
        }

        redirectAttributes.addFlashAttribute("success", "Transaction created successfully.")
        return "redirect:/transactions/${created.id}/edit"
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
        def primaryBill = documentService.getPrimaryBill(id)
        def supportingDocs = documentService.getSupportingDocs(id)

        // Populate form DTO with transaction data
        def form = new TransactionEditForm()
        form.partyId = transaction.party?.id
        form.productId = transaction.product?.id
        form.type = transaction.type.toString()
        form.quantity = transaction.quantity
        form.rate = transaction.rate
        form.discountAmount = transaction.discountAmount ?: 0.0G
        form.transactionDate = transaction.transactionDate.toLocalDate()
        form.paymentTerms = transaction.paymentTerms
        form.dueDate = transaction.dueDate
        form.ewayBillNumber = transaction.ewayBillNumber
        form.initialAmount = initialAmount
        form.initialAccountId = initialAccountId
        form.invoiceNumber = transaction.invoiceNumber
        form.vehicleNumber = transaction.vehicleNumber
        form.remarks = transaction.remarks
        form.shippingAddress = transaction.shippingAddress
        form.dispatchFrom = transaction.dispatchFrom
        form.customerName = transaction.customerName
        form.customerPhone = transaction.customerPhone

        model.addAttribute("form",              form)
        model.addAttribute("transaction",       transaction)
        model.addAttribute("parties",           partyService.getAllParties())
        model.addAttribute("products",          productService.getAllProducts())
        model.addAttribute("accounts",          accountService.getAssetAccounts())
        model.addAttribute("initialAmount",     initialAmount)
        model.addAttribute("initialAccountId",  initialAccountId)
        model.addAttribute("existingAdvanceUsed", existingAdvance)
        model.addAttribute("primaryBill",       primaryBill)
        model.addAttribute("supportingDocs",    supportingDocs)
        model.addAttribute("savedAddresses",    savedAddressRepository.findAllByOrderByLabelAsc())
        return "transaction-edit-form"
    }

    @PostMapping("/{id}/edit")
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('FIRM_EDITOR')")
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

        inputValidator.validateId(form.productId, "product")

        def existing = transactionService.findById(id)
        if (existing == null) throw new InvalidTransactionException("Transaction not found: $id")

        // Party cannot change on edit (TransactionService.validateChanges blocks it). Preserve the
        // bound party. Only customerName / customerPhone are user-editable, and only for walk-ins —
        // regular-party rows keep their original snapshot so historical invoices stay accurate even
        // after a later party rename.
        def newParty = existing.party
        String resolvedCustomerName
        String resolvedCustomerPhone
        if (newParty.isWalkIn) {
            if (!form.customerName?.trim())
                throw new ValidationException("Walk-in customer name is required.")
            resolvedCustomerName = form.customerName.trim()
            resolvedCustomerPhone = form.customerPhone?.trim() ?: null
        } else {
            resolvedCustomerName = existing.customerName
            resolvedCustomerPhone = null
        }

        // Build transaction entity from form DTO
        def transactionDetails = new Transaction()
        transactionDetails.type = TransactionType.valueOf(form.type)
        transactionDetails.quantity = form.quantity
        transactionDetails.rate = form.rate
        transactionDetails.discountAmount = form.discountAmount ?: 0.0G
        // Unchanged date keeps its original time of day.
        transactionDetails.transactionDate = (form.transactionDate == null || form.transactionDate == existing.transactionDate.toLocalDate())
            ? existing.transactionDate : form.transactionDate.atStartOfDay()
        transactionDetails.paymentTerms = form.paymentTerms?.trim() ?: null
        transactionDetails.dueDate = form.dueDate
        transactionDetails.ewayBillNumber = form.ewayBillNumber?.trim() ?: null
        transactionDetails.party = newParty
        transactionDetails.product = productService.getById(form.productId)
        transactionDetails.invoiceNumber = form.invoiceNumber
        transactionDetails.vehicleNumber = form.vehicleNumber
        transactionDetails.remarks = form.remarks
        transactionDetails.shippingAddress = form.shippingAddress?.trim() ?: null
        transactionDetails.dispatchFrom = form.dispatchFrom?.trim() ?: null
        transactionDetails.customerName = resolvedCustomerName
        transactionDetails.customerPhone = resolvedCustomerPhone
        autoSaveAddress(form.shippingAddress)
        autoSaveAddress(form.dispatchFrom)

        inputValidator.validateTransaction(transactionDetails)
        validateInvoiceTerms(transactionDetails)
        if (form.initialAmount != null) {
            inputValidator.validateAmount(form.initialAmount, true)
        }

        Long initialAccountId = (form.initialAmount != null && form.initialAmount > 0)
            ? (form.initialAccountId ?: accountService.getDefaultCashAccount().id)
            : null
        transactionService.updateTransaction(
            id, transactionDetails, newParty.id, form.productId,
            form.initialAmount, initialAccountId
        )
        redirectAttributes.addFlashAttribute("success", "Transaction updated successfully!")
        return "redirect:/transactions"
    }

    // GST rules require 3 copies; label is a URL param (?copy=duplicate|triplicate).
    private static final Map<String, String> COPY_LABELS = [
        original  : 'ORIGINAL FOR RECIPIENT',
        duplicate : 'DUPLICATE FOR TRANSPORTER',
        triplicate: 'TRIPLICATE FOR SUPPLIER'
    ].asImmutable()

    @GetMapping("/{id}/invoice")
    Object viewInvoice(@PathVariable("id") Long id,
                       @RequestParam(defaultValue = "original") String copy,
                       Model model,
                       jakarta.servlet.http.HttpServletResponse response) {
        def transaction = transactionService.getById(id)

        // If a bill PDF/image was uploaded (via import or manual attach), THAT is the invoice.
        // Serve it directly; the app-generated template is only a fallback for SALE B2C with no bill.
        def primaryBill = documentService.getPrimaryBill(id)
        if (primaryBill) {
            return org.springframework.http.ResponseEntity
                .status(org.springframework.http.HttpStatus.FOUND)
                .location(java.net.URI.create("/documents/${primaryBill.id}/view"))
                .build()
        }

        if (!transaction.isRegularInvoiceViewable()) {
            if (transaction.type != TransactionType.SALE) {
                throw new ValidationException("No bill attached. Upload the vendor's invoice from the transaction edit page to view it here.")
            } else {
                throw new ValidationException("B2B transactions require e-Invoice system. Upload the signed invoice from the edit page to view it here.")
            }
        }
        response.setHeader("Cache-Control", "no-cache, no-store, must-revalidate")
        def party = partyService.getById(transaction.partyId)
        def product = productService.getById(transaction.productId)

        def firm = firmSettingsService.getSettings()

        // Bank block on invoice reads from the linked Account (single source of truth
        // with the ledger). Null when unset, deactivated, or wrong type — template hides
        // the block accordingly. getById throws if not found, so use try/catch.
        def bankAccount = null
        if (firm.defaultBankAccountId != null) {
            try {
                def acc = accountService.getById(firm.defaultBankAccountId)
                if (acc.active != false && acc.type == com.trading.app.entity.account.AccountType.BANK) {
                    bankAccount = acc
                }
            } catch (RuntimeException ignored) { /* account gone; render without bank block */ }
        }

        // amount is already net of discount (calculateAmount subtracts it). Gross = qty * rate.
        def gross = (transaction.quantity ?: 0.0G) * (transaction.rate ?: 0.0G)
        def discount = transaction.discountAmount ?: 0.0G
        // GST is the amount stored on the transaction (Transaction.applyProductGst) — the same figure
        // the journal posted — so the printed invoice always agrees with the books.
        def tax = transaction.gstAmount ?: 0.0G
        def taxable = (transaction.amount ?: 0.0G) - tax  // == gross - discount
        // Rate printed must match the stored tax: the product's rate unless it changed after the invoice
        // was issued, in which case the rate implied by the stored tax.
        def productRate = product.gstRate ?: 0.0G
        def gstRate = tax <= 0 || taxable <= 0 ? 0.0G
            : (com.trading.app.service.GstCalculator.calculateGstAmount(taxable, productRate).compareTo(tax) == 0
                ? productRate
                : (tax * 100 / taxable).setScale(2, java.math.RoundingMode.HALF_UP))
        def grandRaw = transaction.amount ?: 0.0G
        def grandRounded = grandRaw.setScale(0, java.math.RoundingMode.HALF_UP)
        def roundOff = grandRounded - grandRaw

        // Inter-state = buyer's GSTIN state code (first 2 digits) differs from firm's stateCode.
        // ponytail: no buyer GSTIN → assume intra-state (B2C default). Add a place-of-supply
        // override param when a real B2C inter-state case comes up.
        def buyerStateCode = party.gstNumber?.take(2)
        def isInterState = buyerStateCode && firm.stateCode && buyerStateCode != firm.stateCode
        def cgstAmount = (tax / 2).setScale(2, java.math.RoundingMode.HALF_UP)
        def sgstAmount = tax - cgstAmount                 // CGST + SGST always add up to the GST posted
        def isB2B = party.gstNumber as boolean

        model.addAttribute("transaction", transaction)
        model.addAttribute("party", party)
        model.addAttribute("product", product)
        model.addAttribute("firm", firm)
        model.addAttribute("bankAccount", bankAccount)
        model.addAttribute("copyNumbers", [1, 2, 3])
        // Sequential invoice number — stamped at create via InvoiceSequenceService.
        // Legacy rows (pre-fySequence) fall back to the current total count.
        def invoiceSequence = transaction.fySequence ?: transactionService.countTransactionsForUser()
        model.addAttribute("invoice", [
            // Sequential invoice number: FY-label/sequence (e.g. 2026-27/1)
            // FY stored at creation (1 April – 31 March); computed only for rows saved before that field existed.
            invoiceNumber: "${transaction.financialYear ?: financialYearService.calculateFinancialYear(transaction.transactionDate.toLocalDate())}/${invoiceSequence}",
            copyLabel: COPY_LABELS[copy?.toLowerCase()] ?: COPY_LABELS.original,
            placeOfSupply: (firm.stateCode && firm.state) ? "${firm.stateCode}-${firm.state}" : null,
            buyerType: isB2B ? 'B2B' : 'B2C',
            amountInWords: amountInWords(grandRounded),
            unitPriceFormatted: String.format("%.2f", transaction.rate),
            quantityFormatted: String.format("%.2f", transaction.quantity),
            grossFormatted: String.format("%.2f", gross),
            hasDiscount: discount > 0,
            discountFormatted: String.format("%.2f", discount),
            amountFormatted: String.format("%.2f", taxable),
            gstRate: gstRate,
            gstRateFormatted: String.format("%.1f", gstRate),
            taxAmountFormatted: String.format("%.2f", tax),
            hasRoundOff: roundOff.compareTo(0.0G) != 0,
            roundOffFormatted: String.format("%.2f", roundOff),
            totalAmountFormatted: String.format("%.2f", grandRounded),
            isInterState: isInterState,
            // CGST/SGST populated for intra-state; IGST for inter-state. The other side is 0.
            cgstRateFormatted: String.format("%.1f", gstRate / 2),
            cgstAmountFormatted: String.format("%.2f", isInterState ? 0.0G : cgstAmount),
            sgstRateFormatted: String.format("%.1f", gstRate / 2),
            sgstAmountFormatted: String.format("%.2f", isInterState ? 0.0G : sgstAmount),
            igstAmountFormatted: String.format("%.2f", isInterState ? tax : 0.0G)
        ])
        return "invoice"
    }

    private void validateInvoiceTerms(Transaction tx) {
        inputValidator.validateStringLength(tx.paymentTerms, "Payment terms", 100)
        inputValidator.validateStringLength(tx.ewayBillNumber, "E-way bill number", 20)
        if (tx.dueDate && tx.dueDate.isBefore(tx.transactionDate.toLocalDate()))
            throw new ValidationException("Due date cannot be before the transaction date.")
    }

    // Silently add a new address to the book so it appears in the pick-list next time.
    // Label = first line of the address; exact duplicates are skipped.
    private void autoSaveAddress(String address) {
        def text = address?.trim()
        if (!text || savedAddressRepository.existsByAddress(text)) return
        String label = text.readLines()[0].take(100)
        savedAddressRepository.save(new SavedAddress(
            firmId: com.trading.app.security.TenantContext.getUserId(),
            label      : label,
            address    : text
        ))
    }


    private static final String[] ONES = ["", "One", "Two", "Three", "Four", "Five", "Six", "Seven",
        "Eight", "Nine", "Ten", "Eleven", "Twelve", "Thirteen", "Fourteen", "Fifteen", "Sixteen",
        "Seventeen", "Eighteen", "Nineteen"]
    private static final String[] TENS = ["", "", "Twenty", "Thirty", "Forty", "Fifty", "Sixty",
        "Seventy", "Eighty", "Ninety"]

    // Indian numbering: crore / lakh / thousand / hundred
    private static String numberInWords(long n) {
        if (n == 0) return ""
        if (n >= 10000000) return "${numberInWords((long)(n / 10000000))} Crore ${numberInWords(n % 10000000)}".trim()
        if (n >= 100000)   return "${numberInWords((long)(n / 100000))} Lakh ${numberInWords(n % 100000)}".trim()
        if (n >= 1000)     return "${numberInWords((long)(n / 1000))} Thousand ${numberInWords(n % 1000)}".trim()
        if (n >= 100)      return "${numberInWords((long)(n / 100))} Hundred ${numberInWords(n % 100)}".trim()
        if (n >= 20)       return "${TENS[(int)(n / 10)]} ${ONES[(int)(n % 10)]}".trim()
        return ONES[(int) n]
    }

    static String amountInWords(BigDecimal amount) {
        def rounded = amount.setScale(2, java.math.RoundingMode.HALF_UP)
        long rupees = rounded.longValue()
        int paise = rounded.remainder(BigDecimal.ONE).movePointRight(2).intValue()
        if (rupees == 0 && paise == 0) return "INR Zero Rupees Only."
        def words = new StringBuilder("INR ")
        if (rupees > 0) words << numberInWords(rupees) << " Rupees"
        if (paise > 0) words << (rupees > 0 ? " and " : "") << numberInWords(paise) << " Paise"
        return words.append(" Only.").toString()
    }

}
