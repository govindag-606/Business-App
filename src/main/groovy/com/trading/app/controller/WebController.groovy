package com.trading.app.controller

import com.trading.app.entity.*
import com.trading.app.service.*
import com.trading.app.util.InputValidator
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.http.HttpHeaders
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.mvc.support.RedirectAttributes

import java.time.LocalDate
import java.time.format.DateTimeParseException

@Controller
class WebController {

    private static final Logger log = LoggerFactory.getLogger(WebController.class)

    @Autowired PartyService        partyService
    @Autowired ProductService      productService
    @Autowired TransactionService  transactionService
    @Autowired CashPaymentService  cashPaymentService
    @Autowired ReportService       reportService
    @Autowired InventoryService    inventoryService
    @Autowired AccountService      accountService
    @Autowired ExpenseService      expenseService
    @Autowired FirmSettingsService firmSettingsService
    @Autowired InputValidator      inputValidator
    @Autowired com.trading.app.util.AdvanceBalanceCalculator advanceBalanceCalculator

    // ─── DASHBOARD ───────────────────────────────────────────────────────────

    @GetMapping("/")
    String dashboard(Model model) {
        // Refresh-on-read so dashboard balance figures match /transactions.
        def parties       = partyService.getAllPartiesWithRefreshedBalances()
        def products      = productService.getAllProducts()
        def stock         = inventoryService.getProductWiseSummary()
        def today         = LocalDate.now()
        def ledger        = reportService.getDailyLedger(today, today)
        def accountSum    = accountService.getBalanceSummary()
        def firmSettings  = firmSettingsService.getSettings()

        model.addAttribute("totalParties",      parties.size())
        model.addAttribute("totalProducts",     products.size())
        model.addAttribute("totalStockValue",   stock.totalValue)
        model.addAttribute("todayTransactions", (ledger.purchases?.size() ?: 0) + (ledger.sales?.size() ?: 0))
        model.addAttribute("recentParties",     parties.take(5))
        model.addAttribute("stockItems",        stock.stockSummary)
        model.addAttribute("accountSummary",    accountSum)
        model.addAttribute("firmSettings",      firmSettings)
        return "dashboard"
    }

    // ─── PARTIES ─────────────────────────────────────────────────────────────

    @GetMapping("/parties")
    String parties(Model model) {
        // Refresh-on-read so /parties always agrees with /transactions.
        model.addAttribute("parties", partyService.getAllPartiesWithRefreshedBalances())
        return "parties"
    }

    @GetMapping("/parties/new")
    String newPartyForm(Model model) {
        model.addAttribute("party", new Party())
        model.addAttribute("hasOpening", false)
        return "party-form"
    }

    @PostMapping("/parties")
    String createParty(@ModelAttribute Party party,
                       RedirectAttributes redirectAttributes) {
        try {
            inputValidator.validateParty(party)
            partyService.createParty(party)
            redirectAttributes.addFlashAttribute("success", "Party created successfully.")
        } catch (RuntimeException e) {
            log.error("Error creating party: {}", e.message)
            redirectAttributes.addFlashAttribute("error", e.message)
            return "redirect:/parties/new"
        } catch (Exception e) {
            log.error("Unexpected error creating party: ", e)
            redirectAttributes.addFlashAttribute("error", "An unexpected error occurred. Please try again.")
            return "redirect:/parties/new"
        }
        return "redirect:/parties"
    }

    @GetMapping("/parties/{id}/edit")
    String editPartyForm(@PathVariable Long id, Model model) {
        model.addAttribute("party", partyService.getById(id))
        model.addAttribute("hasOpening", partyService.hasOpeningBalance(id))
        return "party-form"
    }

    @PostMapping("/parties/{id}")
    String updateParty(@PathVariable Long id, @ModelAttribute Party partyDetails,
                       RedirectAttributes redirectAttributes) {
        try {
            if (!id || id <= 0) {
                throw new RuntimeException("Invalid party ID")
            }
            inputValidator.validateParty(partyDetails)
            partyService.updateParty(id, partyDetails)
            redirectAttributes.addFlashAttribute("success", "Party updated successfully.")
        } catch (RuntimeException e) {
            log.error("Error updating party {}: {}", id, e.message)
            redirectAttributes.addFlashAttribute("error", e.message)
            return "redirect:/parties/${id}/edit"
        } catch (Exception e) {
            log.error("Unexpected error updating party {}: ", id, e)
            redirectAttributes.addFlashAttribute("error", "An unexpected error occurred. Please try again.")
            return "redirect:/parties/${id}/edit"
        }
        return "redirect:/parties"
    }

    @GetMapping("/parties/{id}/summary")
    String partySummary(@PathVariable Long id, Model model) {
        model.addAttribute("summary", partyService.getPartySummary(id))
        return "party-summary"
    }

    @GetMapping("/parties/{id}/history")
    String partyHistory(@PathVariable Long id, Model model) {
        model.addAttribute("ledger", partyService.getPartyLedger(id))
        return "party-history"
    }

    // ─── PRODUCTS ────────────────────────────────────────────────────────────

    @GetMapping("/products")
    String products(Model model) {
        model.addAttribute("products", productService.getAllProducts())
        return "products"
    }

    @GetMapping("/products/new")
    String newProductForm(Model model) {
        model.addAttribute("product", new Product())
        return "product-form"
    }

    @PostMapping("/products")
    String createProduct(@ModelAttribute Product product,
                         RedirectAttributes redirectAttributes) {
        try {
            if (!product || !product.name || product.name.trim().isEmpty()) {
                throw new RuntimeException("Product name cannot be empty")
            }
            if (product.name.length() > 255) {
                throw new RuntimeException("Product name cannot exceed 255 characters")
            }
            if (!product.unit || product.unit.trim().isEmpty()) {
                throw new RuntimeException("Product unit cannot be empty")
            }
            productService.createProduct(product)
            redirectAttributes.addFlashAttribute("success", "Product created successfully.")
        } catch (RuntimeException e) {
            log.error("Error creating product: {}", e.message)
            redirectAttributes.addFlashAttribute("error", e.message)
            return "redirect:/products"
        } catch (Exception e) {
            log.error("Unexpected error creating product: ", e)
            redirectAttributes.addFlashAttribute("error", "An unexpected error occurred. Please try again.")
            return "redirect:/products"
        }
        return "redirect:/products"
    }

    @GetMapping("/products/{id}/edit")
    String editProductForm(@PathVariable Long id, Model model) {
        model.addAttribute("product", productService.getById(id))
        return "product-form"
    }

    @PostMapping("/products/{id}")
    String updateProduct(@PathVariable Long id, @ModelAttribute Product details,
                         RedirectAttributes redirectAttributes) {
        try {
            if (!id || id <= 0) {
                throw new RuntimeException("Invalid product ID")
            }
            if (!details || !details.name || details.name.trim().isEmpty()) {
                throw new RuntimeException("Product name cannot be empty")
            }
            if (details.name.length() > 255) {
                throw new RuntimeException("Product name cannot exceed 255 characters")
            }
            if (!details.unit || details.unit.trim().isEmpty()) {
                throw new RuntimeException("Product unit cannot be empty")
            }
            productService.updateProduct(id, details)
            redirectAttributes.addFlashAttribute("success", "Product updated successfully.")
        } catch (RuntimeException e) {
            log.error("Error updating product {}: {}", id, e.message)
            redirectAttributes.addFlashAttribute("error", e.message)
            return "redirect:/products"
        } catch (Exception e) {
            log.error("Unexpected error updating product {}: ", id, e)
            redirectAttributes.addFlashAttribute("error", "An unexpected error occurred. Please try again.")
            return "redirect:/products"
        }
        return "redirect:/products"
    }

    @GetMapping("/products/{id}/delete")
    String deleteProduct(@PathVariable Long id, RedirectAttributes redirectAttributes) {
        try {
            if (!id || id <= 0) {
                throw new RuntimeException("Invalid product ID")
            }
            productService.deleteProduct(id)
            redirectAttributes.addFlashAttribute("success", "Product deleted successfully.")
        } catch (RuntimeException e) {
            log.error("Error deleting product {}: {}", id, e.message)
            redirectAttributes.addFlashAttribute("error", e.message)
        } catch (Exception e) {
            log.error("Unexpected error deleting product {}: ", id, e)
            redirectAttributes.addFlashAttribute("error", "An unexpected error occurred. Please try again.")
        }
        return "redirect:/products"
    }

    // ─── TRANSACTIONS ────────────────────────────────────────────────────────

    @GetMapping("/transactions")
    String transactions(Model model,
                        @RequestParam(required = false) String type,
                        @RequestParam(required = false) Long partyId) {
        def all = transactionService.getAllTransactions()
        if (type)    all = all.findAll { it.type == type }
        if (partyId) all = all.findAll { it.party.id == partyId }
        model.addAttribute("transactions",   all)
        model.addAttribute("parties",        partyService.getAllParties())
        model.addAttribute("filterType",     type)
        model.addAttribute("filterPartyId",  partyId)
        return "transactions"
    }

    @GetMapping("/transactions/new")
    String newTransactionForm(Model model,
                              @RequestParam(required = false) Long partyId) {
        def parties  = partyService.getAllParties()
        def products = productService.getAllProducts()
        model.addAttribute("transaction",    new Transaction())
        model.addAttribute("parties",        parties)
        model.addAttribute("products",       products)
        model.addAttribute("accounts",       accountService.getAllAccounts())
        model.addAttribute("selectedPartyId", partyId)

        if (partyId) {
            def party = partyService.getById(partyId)
            if (party.type == "SUPPLIER") model.addAttribute("defaultType", "PURCHASE")
            if (party.type == "BUYER")    model.addAttribute("defaultType", "SALE")
        }
        return "transaction-form"
    }

    @PostMapping("/transactions")
    String createTransaction(@RequestParam Long partyId,
                             @RequestParam Long productId,
                             @RequestParam BigDecimal quantity,
                             @RequestParam BigDecimal rate,
                             @RequestParam(required = false) String type,
                             @RequestParam(required = false, defaultValue = "0") BigDecimal paidAmount,
                             @RequestParam(required = false, defaultValue = "false") Boolean useAdvance,
                             @RequestParam(required = false, defaultValue = "0") BigDecimal advanceAmount,
                             @RequestParam(required = false) String invoiceNumber,
                             @RequestParam(required = false) String vehicleNumber,
                             @RequestParam(required = false) String remarks,
                             RedirectAttributes redirectAttributes) {
        try {
            if (!partyId || partyId <= 0) {
                throw new RuntimeException("Invalid party ID")
            }
            if (!productId || productId <= 0) {
                throw new RuntimeException("Invalid product ID")
            }

            def party   = partyService.getById(partyId)
            def product = productService.getById(productId)

            // Validate/default transaction type BEFORE creating entity
            String transactionType = type ?: (party.type == "SUPPLIER" ? "PURCHASE" : "SALE")
            if (!['PURCHASE', 'SALE'].contains(transactionType)) {
                throw new RuntimeException("Transaction type must be PURCHASE or SALE")
            }

            def transaction = new Transaction(
                party           : party,
                product         : product,
                quantity        : quantity,
                rate            : rate,
                transactionDate : LocalDate.now(),
                paidAmount      : paidAmount ?: 0.0,
                type            : transactionType,
                invoiceNumber   : invoiceNumber,
                vehicleNumber   : vehicleNumber,
                remarks         : remarks
            )

            inputValidator.validateTransaction(transaction)
            inputValidator.validateAmount(transaction.paidAmount, true)
            transaction.calculateAmount()

            // CRITICAL: Validate total paid amount doesn't exceed transaction amount
            BigDecimal totalPaid = (transaction.paidAmount ?: 0.0)
            BigDecimal advance = 0.0

            if (useAdvance && advanceAmount && advanceAmount > 0) {
                inputValidator.validateAmount(advanceAmount)
                totalPaid = (transaction.paidAmount ?: 0.0) + advanceAmount

                // Prevent overpayment
                if (totalPaid > transaction.amount) {
                    throw new RuntimeException("Payment amount cannot exceed transaction total")
                }

                BigDecimal usable = advanceBalanceCalculator.calculateUsableAdvance(party, transaction.type)
                BigDecimal remaining = transaction.amount - (transaction.paidAmount ?: 0.0)
                if (advanceAmount > usable) {
                    throw new RuntimeException(
                        "Advance amount (₹${advanceAmount}) exceeds ${party.name}'s available advance of ₹${usable}. " +
                        "Reduce the advance applied, or record more advance for this party first."
                    )
                }
                if (advanceAmount > remaining) {
                    throw new RuntimeException(
                        "Advance amount (₹${advanceAmount}) exceeds the unpaid balance of this transaction (₹${remaining}). " +
                        "This transaction only needs ₹${remaining} more to be fully paid."
                    )
                }
                advance = advanceAmount
            } else {
                // Even without advance, check if initial payment alone exceeds amount
                if (totalPaid > transaction.amount) {
                    throw new RuntimeException("Payment amount cannot exceed transaction total")
                }
            }
            Long initialAccountId = (transaction.paidAmount > 0) ? accountService.getDefaultCashAccount().id : null
            transactionService.createTransaction(transaction, advance, initialAccountId)
            redirectAttributes.addFlashAttribute("success", "Transaction created successfully.")
        } catch (RuntimeException e) {
            log.error("Error creating transaction: {}", e.message)
            redirectAttributes.addFlashAttribute("error", e.message)
            return "redirect:/transactions/new"
        } catch (Exception e) {
            log.error("Unexpected error creating transaction: ", e)
            Throwable cause = e.cause
            while (cause != null) {
                log.error("Caused by: {} - {}", cause.class.simpleName, cause.message)
                cause = cause.cause
            }
            String errorMsg = e.cause?.message ?: e.message ?: "An unexpected error occurred"
            redirectAttributes.addFlashAttribute("error", errorMsg)
            return "redirect:/transactions/new"
        }
        return "redirect:/transactions"
    }

    @GetMapping("/transactions/{id}/edit")
    String editTransactionForm(@PathVariable Long id, Model model) {
        def transaction = transactionService.getById(id)
        def initialPayment = transaction.paymentHistory?.find { it.remarks == "Initial payment" }
        def initialAmount     = initialPayment?.amount ?: 0.0
        def initialAccountId  = initialPayment?.account?.id
        def existingAdvance   = transaction.paymentHistory?.find { it.paymentMode == "ADVANCE" }?.amount ?: 0.0

        model.addAttribute("transaction",       transaction)
        model.addAttribute("parties",           partyService.getAllParties())
        model.addAttribute("products",          productService.getAllProducts())
        model.addAttribute("accounts",          accountService.getAllAccounts())
        model.addAttribute("initialAmount",     initialAmount)
        model.addAttribute("initialAccountId",  initialAccountId)
        model.addAttribute("existingAdvanceUsed", existingAdvance)
        return "transaction-edit-form"
    }

    @PostMapping("/transactions/{id}/edit")
    String updateTransaction(@PathVariable Long id,
                             @ModelAttribute Transaction transactionDetails,
                             @RequestParam Long partyId,
                             @RequestParam Long productId,
                             @RequestParam(required = false) BigDecimal initialAmount,
                             @RequestParam(required = false) Boolean useAdvanceEdit,
                             @RequestParam(required = false) BigDecimal advanceAmountEdit,
                             @RequestParam(required = false) String invoiceNumber,
                             @RequestParam(required = false) String vehicleNumber,
                             @RequestParam(required = false) String remarks,
                             RedirectAttributes redirectAttributes) {
        try {
            if (!id || id <= 0) {
                throw new RuntimeException("Invalid transaction ID")
            }
            if (!partyId || partyId <= 0) {
                throw new RuntimeException("Invalid party ID")
            }
            if (!productId || productId <= 0) {
                throw new RuntimeException("Invalid product ID")
            }

            transactionDetails.product = productService.getById(productId)
            transactionDetails.invoiceNumber = invoiceNumber
            transactionDetails.vehicleNumber = vehicleNumber
            transactionDetails.remarks = remarks
            inputValidator.validateTransaction(transactionDetails)
            if (initialAmount != null) {
                inputValidator.validateAmount(initialAmount, true)
            }
            if (useAdvanceEdit && advanceAmountEdit) {
                inputValidator.validateAmount(advanceAmountEdit)
            }

            Long initialAccountId = (initialAmount != null && initialAmount > 0)
                ? accountService.getDefaultCashAccount().id : null
            transactionService.updateTransaction(
                id, transactionDetails, partyId, productId,
                initialAmount, useAdvanceEdit, advanceAmountEdit, initialAccountId
            )
            redirectAttributes.addFlashAttribute("success", "Transaction updated successfully!")
        } catch (RuntimeException e) {
            log.error("Error updating transaction {}: {}", id, e.message)
            redirectAttributes.addFlashAttribute("error", e.message)
            return "redirect:/transactions/${id}/edit"
        } catch (Exception e) {
            log.error("Unexpected error updating transaction {}: ", id, e)
            redirectAttributes.addFlashAttribute("error", "An unexpected error occurred. Please try again.")
            return "redirect:/transactions/${id}/edit"
        }
        return "redirect:/transactions"
    }

    @GetMapping("/transactions/{id}/add-payment")
    String addPaymentForm(@PathVariable Long id, Model model) {
        def transaction = transactionService.getById(id)
        if (!transaction.fullyPaid) {
            model.addAttribute("transaction", transaction)
            model.addAttribute("accounts",    accountService.getAllAccounts())
            // Pre-select the default cash account so CASH payments work without manual picking.
            try {
                model.addAttribute("defaultAccountId", accountService.getDefaultCashAccount().id)
            } catch (RuntimeException ignored) {
                // No cash account configured — leave unselected, user will see the validation error.
            }
            return "transaction-payment-form"
        }
        return "redirect:/transactions"
    }

    @PostMapping("/transactions/{id}/add-payment")
    String addPayment(@PathVariable Long id,
                      @RequestParam BigDecimal paymentAmount,
                      @RequestParam String paymentMode,
                      @RequestParam(required = false) String referenceNumber,
                      @RequestParam(required = false) String remarks,
                      @RequestParam(required = false, defaultValue = "false") Boolean useAdvancePayment,
                      @RequestParam(required = false, defaultValue = "0") BigDecimal advanceAmountPayment,
                      @RequestParam(required = false) Long accountId,
                      RedirectAttributes redirectAttributes) {
        try {
            if (!id || id <= 0) {
                throw new RuntimeException("Invalid transaction ID")
            }
            if (!paymentMode || paymentMode.trim().isEmpty()) {
                throw new RuntimeException("Payment mode cannot be empty")
            }

            BigDecimal finalAmount = useAdvancePayment ? advanceAmountPayment : paymentAmount
            String     finalMode   = useAdvancePayment ? "ADVANCE"            : paymentMode
            String     finalRemarks = useAdvancePayment ? "Paid from advance balance" : (remarks ?: "Additional payment")
            Long       finalAccountId = useAdvancePayment ? null : accountId

            inputValidator.validateAmount(finalAmount)
            inputValidator.validateStringLength(finalRemarks, "Remarks", 500)

            transactionService.addPaymentToTransaction(id, finalAmount, finalMode, referenceNumber ?: "", finalRemarks, finalAccountId)
            redirectAttributes.addFlashAttribute("success", "Payment added successfully.")
        } catch (RuntimeException e) {
            log.error("Error adding payment to transaction {}: {}", id, e.message)
            redirectAttributes.addFlashAttribute("error", e.message)
            return "redirect:/transactions/${id}/add-payment"
        } catch (Exception e) {
            log.error("Unexpected error adding payment to transaction {}: ", id, e)
            redirectAttributes.addFlashAttribute("error", "An unexpected error occurred. Please try again.")
            return "redirect:/transactions/${id}/add-payment"
        }
        return "redirect:/transactions"
    }

    @GetMapping("/transactions/{transactionId}/delete-payment/{paymentId}")
    String deletePayment(@PathVariable Long transactionId,
                         @PathVariable Long paymentId,
                         RedirectAttributes redirectAttributes) {
        try {
            if (!transactionId || transactionId <= 0) {
                throw new RuntimeException("Invalid transaction ID")
            }
            if (!paymentId || paymentId <= 0) {
                throw new RuntimeException("Invalid payment ID")
            }
            transactionService.deletePayment(transactionId, paymentId)
            redirectAttributes.addFlashAttribute("success", "Payment deleted successfully.")
        } catch (RuntimeException e) {
            log.error("Error deleting payment {} from transaction {}: {}", paymentId, transactionId, e.message)
            redirectAttributes.addFlashAttribute("error", e.message)
        } catch (Exception e) {
            log.error("Unexpected error deleting payment {} from transaction {}: ", paymentId, transactionId, e)
            redirectAttributes.addFlashAttribute("error", "An unexpected error occurred. Please try again.")
        }
        return "redirect:/transactions/${transactionId}/edit"
    }

    @PostMapping("/transactions/{id}/clear-payments")
    String clearAllPayments(@PathVariable Long id, RedirectAttributes redirectAttributes) {
        try {
            if (!id || id <= 0) {
                throw new RuntimeException("Invalid transaction ID")
            }
            transactionService.clearAllPayments(id)
            redirectAttributes.addFlashAttribute("success", "All payments cleared successfully.")
        } catch (RuntimeException e) {
            log.error("Error clearing payments for transaction {}: {}", id, e.message)
            redirectAttributes.addFlashAttribute("error", e.message)
        } catch (Exception e) {
            log.error("Unexpected error clearing payments for transaction {}: ", id, e)
            redirectAttributes.addFlashAttribute("error", "An unexpected error occurred. Please try again.")
        }
        return "redirect:/transactions/${id}/edit"
    }

    // ─── CASH PAYMENTS ───────────────────────────────────────────────────────

    @GetMapping("/cash-payments")
    String cashPayments(Model model) {
        model.addAttribute("payments", cashPaymentService.getAllCashPayments())
        return "cash-payments"
    }

    @GetMapping("/cash-payments/new")
    String newCashPaymentForm(Model model,
                              @RequestParam(required = false) Long partyId) {
        model.addAttribute("payment",         new CashPayment())
        model.addAttribute("parties",         partyService.getAllParties())
        model.addAttribute("accounts",        accountService.getAllAccounts())
        model.addAttribute("selectedPartyId", partyId)
        // Pre-select the default cash account so PAID/RECEIVED entries always
        // get tied to an account — without this, payments with account=null are
        // invisible to AccountService.computeBalance and /accounts shows wrong totals.
        try {
            model.addAttribute("defaultAccountId", accountService.getDefaultCashAccount().id)
        } catch (RuntimeException ignored) {
            // No cash account — user will see the validation error.
        }
        return "cash-payment-form"
    }

    @PostMapping("/cash-payments")
    String createCashPayment(@RequestParam Long partyId,
                             @RequestParam String type,
                             @RequestParam BigDecimal amount,
                             @RequestParam String paymentDate,
                             @RequestParam String paymentMode,
                             @RequestParam String description,
                             @RequestParam(required = false) String referenceNumber,
                             @RequestParam(required = false) String remarks,
                             @RequestParam(required = false) Long accountId,
                             RedirectAttributes redirectAttributes) {
        try {
            log.info("Creating cash payment - partyId: {}, type: {}, amount: {}, paymentDate: {}, paymentMode: {}, description: {}",
                partyId, type, amount, paymentDate, paymentMode, description)

            // Validate required fields
            if (!partyId || partyId <= 0) {
                throw new RuntimeException("Invalid party ID")
            }
            if (!type || type.trim().isEmpty()) {
                throw new RuntimeException("Payment type cannot be empty")
            }
            if (!paymentMode || paymentMode.trim().isEmpty()) {
                throw new RuntimeException("Payment mode cannot be empty")
            }
            if (!description || description.trim().isEmpty()) {
                throw new RuntimeException("Description cannot be empty")
            }

            // Validate enum values BEFORE trying to persist
            if (!['RECEIVED', 'PAID'].contains(type)) {
                throw new RuntimeException("Payment type must be RECEIVED or PAID")
            }
            if (!['CASH', 'CHEQUE', 'ONLINE', 'BANK_TRANSFER'].contains(paymentMode)) {
                throw new RuntimeException("Payment mode must be CASH, CHEQUE, ONLINE, or BANK_TRANSFER")
            }
            // Account must be selected so the cash movement shows up on /accounts.
            // (Internal opening-balance entries bypass this controller and set account=null deliberately.)
            if (!accountId || accountId <= 0) {
                throw new RuntimeException("Account is required so the cash movement is tracked on the Accounts page.")
            }

            // Validate other fields
            inputValidator.validateAmount(amount)
            LocalDate parsedDate = inputValidator.validateLocalDate(paymentDate)
            inputValidator.validateStringLength(description, "Description", 500)
            inputValidator.validateStringLength(remarks, "Remarks", 500)

            log.debug("All validations passed for cash payment")

            def party   = partyService.getById(partyId)
            def payment = new CashPayment(
                party          : party,
                type           : PaymentType.valueOf(type),
                amount         : amount,
                paymentDate    : parsedDate,
                paymentMode    : paymentMode,
                description    : description,
                referenceNumber: referenceNumber,
                remarks        : remarks
            )
            if (accountId && accountId > 0) {
                payment.account = accountService.getById(accountId)
            }
            cashPaymentService.createCashPayment(payment)
            redirectAttributes.addFlashAttribute("success", "Cash payment created successfully.")
        } catch (RuntimeException e) {
            log.error("Error creating cash payment: {}", e.message)
            // Extract root cause from nested exceptions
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

    // ─── INVENTORY ───────────────────────────────────────────────────────────

    @GetMapping("/inventory")
    String inventory(Model model) {
        def data = productService.getProductWiseSummary()
        model.addAttribute("inventory",     data.stockSummary)
        model.addAttribute("totalValue",    data.totalValue)
        model.addAttribute("totalQuantity", data.totalQuantity)
        model.addAttribute("totalProducts", data.totalProducts)
        return "inventory"
    }

    // ─── REPORTS ─────────────────────────────────────────────────────────────

    @GetMapping("/reports")
    String reports(Model model,
                   @RequestParam(required = false) String fromDate,
                   @RequestParam(required = false) String toDate,
                   @RequestParam(required = false, defaultValue = "month") String period) {

        try {
            LocalDate from, to
            switch (period) {
                case "today":   from = to = LocalDate.now(); break
                case "week":    from = LocalDate.now().minusDays(7);  to = LocalDate.now(); break
                case "quarter": from = LocalDate.now().minusDays(90); to = LocalDate.now(); break
                case "custom":
                    from = fromDate ? inputValidator.validateLocalDate(fromDate) : LocalDate.now().minusDays(30)
                    to   = toDate   ? inputValidator.validateLocalDate(toDate)   : LocalDate.now()
                    if (from.isAfter(to)) {
                        throw new RuntimeException("From date cannot be after To date")
                    }
                    break
                default: // month
                    from = LocalDate.now().minusDays(30); to = LocalDate.now(); period = "month"
            }

            model.addAttribute("reportData", reportService.getEnhancedReports(from, to))
            model.addAttribute("period",     period)
            model.addAttribute("fromDate",   from.toString())
            model.addAttribute("toDate",     to.toString())
        } catch (RuntimeException e) {
            log.error("Error generating report: {}", e.message)
            model.addAttribute("error", e.message)
            model.addAttribute("period", period)
            model.addAttribute("reportData", [:])
        } catch (Exception e) {
            log.error("Unexpected error generating report: ", e)
            model.addAttribute("error", "An unexpected error occurred while generating the report.")
            model.addAttribute("period", period)
            model.addAttribute("reportData", [:])
        }
        return "reports"
    }

    @GetMapping("/daily-ledger")
    String dailyLedger(@RequestParam(required = false) String fromDate,
                       @RequestParam(required = false) String toDate,
                       Model model) {
        try {
            LocalDate from = fromDate ? inputValidator.validateLocalDate(fromDate) : LocalDate.now()
            LocalDate to   = toDate   ? inputValidator.validateLocalDate(toDate)   : LocalDate.now()
            if (from.isAfter(to)) {
                throw new RuntimeException("From date cannot be after To date")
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
    ResponseEntity<String> exportDailyLedger(@RequestParam(required = false) String fromDate,
                                             @RequestParam(required = false) String toDate) {
        try {
            LocalDate from = fromDate ? inputValidator.validateLocalDate(fromDate) : LocalDate.now()
            LocalDate to   = toDate   ? inputValidator.validateLocalDate(toDate)   : LocalDate.now()
            if (from.isAfter(to)) {
                throw new RuntimeException("From date cannot be after To date")
            }
            def ledger = reportService.getDailyLedger(from, to)

            def sb = new StringBuilder()
            sb.append("Type,Date,Party,Product,Quantity,Amount\n")
            ledger.purchases?.each { p ->
                sb.append("PURCHASE,${p.transactionDate},${p.party.name},${p.product.name},${p.quantity},${p.amount}\n")
            }
            ledger.sales?.each { s ->
                sb.append("SALE,${s.transactionDate},${s.party.name},${s.product.name},${s.quantity},${s.amount}\n")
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

    // ─── API (AJAX) ───────────────────────────────────────────────────────────

    @GetMapping("/api/parties/{id}/advance-balance")
    @ResponseBody
    Map getPartyAdvanceBalance(@PathVariable Long id) {
        try {
            if (!id || id <= 0) {
                return [error: "Invalid party ID", advanceBalance: 0.0]
            }
            [advanceBalance: partyService.getAdvanceBalance(id)]
        } catch (RuntimeException e) {
            log.warn("Error retrieving advance balance for party {}: {}", id, e.message)
            [error: e.message, advanceBalance: 0.0]
        } catch (Exception e) {
            log.error("Unexpected error retrieving advance balance for party {}: ", id, e)
            [error: "An unexpected error occurred.", advanceBalance: 0.0]
        }
    }

    @GetMapping("/api/products/{id}/stock")
    @ResponseBody
    Map getProductStock(@PathVariable Long id) {
        try {
            if (!id || id <= 0) {
                return [error: "Invalid product ID", quantity: 0, unit: "", productName: ""]
            }
            def product = productService.getById(id)
            [
                quantity   : inventoryService.getQuantity(product),
                unit       : product.unit,
                productName: product.name
            ]
        } catch (RuntimeException e) {
            log.warn("Error retrieving stock for product {}: {}", id, e.message)
            [error: e.message, quantity: 0, unit: "", productName: ""]
        } catch (Exception e) {
            log.error("Unexpected error retrieving stock for product {}: ", id, e)
            [error: "An unexpected error occurred.", quantity: 0, unit: "", productName: ""]
        }
    }

    @GetMapping("/api/transactions/{transactionId}/stock")
    @ResponseBody
    Map getAvailableStockForEdit(@PathVariable Long transactionId,
                                 @RequestParam(required = false) Long productId) {
        try {
            if (!transactionId || transactionId <= 0) {
                return [error: "Invalid transaction ID"]
            }
            def transaction = transactionService.getById(transactionId)
            if (productId && productId <= 0) {
                return [error: "Invalid product ID"]
            }
            def product     = productId ? productService.getById(productId) : transaction.product
            return inventoryService.stockInfoForEdit(transactionId, product)
        } catch (RuntimeException e) {
            log.warn("Error retrieving available stock for edit - transaction {}, product {}: {}", transactionId, productId, e.message)
            [error: e.message]
        } catch (Exception e) {
            log.error("Unexpected error retrieving available stock for edit - transaction {}, product {}: ", transactionId, productId, e)
            [error: "An unexpected error occurred."]
        }
    }

    @GetMapping("/api/parties/{id}/available-advance")
    @ResponseBody
    Map getAvailableAdvance(@PathVariable Long id,
                            @RequestParam String transactionType,
                            @RequestParam(required = false) BigDecimal dueAmount,
                            @RequestParam(required = false) Long transactionId) {
        try {
            cashPaymentService.calculateAvailableAdvance(id, dueAmount, transactionType, transactionId)
        } catch (Exception e) {
            [availableAdvance: 0.0, maxAdvance: 0.0, error: e.message]
        }
    }

    // ─── ACCOUNTS ────────────────────────────────────────────────────────────

    @GetMapping("/accounts")
    String accounts(Model model) {
        model.addAttribute("summary", accountService.getBalanceSummary())
        return "accounts"
    }

    @GetMapping("/accounts/new")
    String newAccountForm(Model model) {
        model.addAttribute("account", new Account())
        return "account-form"
    }

    @PostMapping("/accounts")
    String createAccount(@ModelAttribute Account account,
                         RedirectAttributes redirectAttributes) {
        try {
            if (!account || !account.name || account.name.trim().isEmpty()) {
                throw new RuntimeException("Account name cannot be empty")
            }
            if (account.name.length() > 255) {
                throw new RuntimeException("Account name cannot exceed 255 characters")
            }
            if (!account.type || account.type.trim().isEmpty()) {
                throw new RuntimeException("Account type must be specified")
            }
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
    String editAccountForm(@PathVariable Long id, Model model) {
        model.addAttribute("account", accountService.getById(id))
        return "account-form"
    }

    @PostMapping("/accounts/{id}")
    String updateAccount(@PathVariable Long id,
                         @ModelAttribute Account details,
                         RedirectAttributes redirectAttributes) {
        try {
            if (!id || id <= 0) {
                throw new RuntimeException("Invalid account ID")
            }
            if (!details || !details.name || details.name.trim().isEmpty()) {
                throw new RuntimeException("Account name cannot be empty")
            }
            if (details.name.length() > 255) {
                throw new RuntimeException("Account name cannot exceed 255 characters")
            }
            if (!details.type || details.type.trim().isEmpty()) {
                throw new RuntimeException("Account type must be specified")
            }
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
    String createExpense(@RequestParam String expenseDate,
                         @RequestParam BigDecimal amount,
                         @RequestParam String category,
                         @RequestParam String description,
                         @RequestParam(required = false) String paidTo,
                         @RequestParam Long accountId,
                         RedirectAttributes redirectAttributes) {
        try {
            if (!category || category.trim().isEmpty()) {
                throw new RuntimeException("Expense category cannot be empty")
            }
            if (!description || description.trim().isEmpty()) {
                throw new RuntimeException("Description cannot be empty")
            }
            if (!accountId || accountId <= 0) {
                throw new RuntimeException("Invalid account ID")
            }

            inputValidator.validateAmount(amount)
            LocalDate parsedDate = inputValidator.validateLocalDate(expenseDate)
            inputValidator.validateStringLength(category, "Category", 100)
            inputValidator.validateStringLength(description, "Description", 500)
            inputValidator.validateStringLength(paidTo, "Paid to", 255)

            def expense = new Expense(
                expenseDate : parsedDate,
                amount      : amount,
                category    : category,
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
    String deleteExpense(@PathVariable Long id, RedirectAttributes redirectAttributes) {
        try {
            if (!id || id <= 0) {
                throw new RuntimeException("Invalid expense ID")
            }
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

    // ─── FIRM SETTINGS ────────────────────────────────────────────────────────

    @GetMapping("/settings")
    String firmSettings(Model model) {
        model.addAttribute("settings", firmSettingsService.getSettings())
        return "firm-settings-form"
    }

    @PostMapping("/settings")
    String saveFirmSettings(@RequestParam String firmName,
                            @RequestParam(required = false) String ownerName,
                            @RequestParam(required = false) String financialYearStart,
                            RedirectAttributes redirectAttributes) {
        try {
            if (!firmName || firmName.trim().isEmpty()) {
                throw new RuntimeException("Firm name cannot be empty")
            }
            inputValidator.validateStringLength(firmName, "Firm name", 255)
            inputValidator.validateStringLength(ownerName, "Owner name", 255)

            LocalDate financialYear = financialYearStart ? inputValidator.validateLocalDate(financialYearStart) : LocalDate.now().withMonth(4).withDayOfMonth(1)

            def settings = new FirmSettings(
                firmName           : firmName,
                ownerName          : ownerName ?: "",
                financialYearStart : financialYear
            )
            firmSettingsService.saveSettings(settings)
            redirectAttributes.addFlashAttribute("success", "Settings saved successfully.")
        } catch (RuntimeException e) {
            log.error("Error saving firm settings: {}", e.message)
            redirectAttributes.addFlashAttribute("error", e.message)
        } catch (Exception e) {
            log.error("Unexpected error saving firm settings: ", e)
            redirectAttributes.addFlashAttribute("error", "An unexpected error occurred. Please try again.")
        }
        return "redirect:/settings"
    }
}
