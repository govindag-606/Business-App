package com.trading.app.controller

import com.trading.app.entity.*
import com.trading.app.service.*
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.http.HttpHeaders
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.mvc.support.RedirectAttributes

import java.time.LocalDate

@Controller
class WebController {

    @Autowired PartyService        partyService
    @Autowired ProductService      productService
    @Autowired TransactionService  transactionService
    @Autowired CashPaymentService  cashPaymentService
    @Autowired ReportService       reportService
    @Autowired InventoryService    inventoryService
    @Autowired AccountService      accountService
    @Autowired ExpenseService      expenseService
    @Autowired FirmSettingsService firmSettingsService

    // ─── DASHBOARD ───────────────────────────────────────────────────────────

    @GetMapping("/")
    String dashboard(Model model) {
        def parties       = partyService.getAllParties()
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
        model.addAttribute("parties", partyService.getAllParties())
        return "parties"
    }

    @GetMapping("/parties/new")
    String newPartyForm(Model model) {
        model.addAttribute("party", new Party())
        return "party-form"
    }

    @PostMapping("/parties")
    String createParty(@ModelAttribute Party party) {
        partyService.createParty(party)
        return "redirect:/parties"
    }

    @GetMapping("/parties/{id}/edit")
    String editPartyForm(@PathVariable Long id, Model model) {
        model.addAttribute("party", partyService.getById(id))
        return "party-form"
    }

    @PostMapping("/parties/{id}")
    String updateParty(@PathVariable Long id, @ModelAttribute Party partyDetails) {
        partyService.updateParty(id, partyDetails)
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
    String createProduct(@ModelAttribute Product product) {
        productService.createProduct(product)
        return "redirect:/products"
    }

    @GetMapping("/products/{id}/edit")
    String editProductForm(@PathVariable Long id, Model model) {
        model.addAttribute("product", productService.getById(id))
        return "product-form"
    }

    @PostMapping("/products/{id}")
    String updateProduct(@PathVariable Long id, @ModelAttribute Product details) {
        productService.updateProduct(id, details)
        return "redirect:/products"
    }

    @GetMapping("/products/{id}/delete")
    String deleteProduct(@PathVariable Long id, RedirectAttributes redirectAttributes) {
        try {
            productService.deleteProduct(id)
        } catch (Exception e) {
            redirectAttributes.addFlashAttribute("error", e.message)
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
        model.addAttribute("selectedPartyId", partyId)

        if (partyId) {
            def party = partyService.getById(partyId)
            if (party.type == "SUPPLIER") model.addAttribute("defaultType", "PURCHASE")
            if (party.type == "BUYER")    model.addAttribute("defaultType", "SALE")
        }
        return "transaction-form"
    }

    @PostMapping("/transactions")
    String createTransaction(@ModelAttribute Transaction transaction,
                             @RequestParam Long partyId,
                             @RequestParam Long productId,
                             @RequestParam(required = false) String type,
                             @RequestParam(required = false, defaultValue = "0") BigDecimal paidAmount,
                             @RequestParam(required = false, defaultValue = "false") Boolean useAdvance,
                             @RequestParam(required = false, defaultValue = "0") BigDecimal advanceAmount,
                             RedirectAttributes redirectAttributes) {
        try {
            def party   = partyService.getById(partyId)
            def product = productService.getById(productId)

            transaction.party           = party
            transaction.product         = product
            transaction.transactionDate = LocalDate.now()
            transaction.paidAmount      = paidAmount ?: 0.0
            transaction.type = type ?: (party.type == "SUPPLIER" ? "PURCHASE" : "SALE")

            BigDecimal advance = (useAdvance && advanceAmount > 0) ? advanceAmount : 0.0
            transactionService.createTransaction(transaction, advance)
        } catch (Exception e) {
            redirectAttributes.addFlashAttribute("error", e.message)
            return "redirect:/transactions/new"
        }
        return "redirect:/transactions"
    }

    @GetMapping("/transactions/{id}/edit")
    String editTransactionForm(@PathVariable Long id, Model model) {
        def transaction = transactionService.getById(id)
        def initialAmount     = transaction.paymentHistory?.find { it.remarks == "Initial payment" }?.amount ?: 0.0
        def existingAdvance   = transaction.paymentHistory?.find { it.paymentMode == "ADVANCE"       }?.amount ?: 0.0

        model.addAttribute("transaction",       transaction)
        model.addAttribute("parties",           partyService.getAllParties())
        model.addAttribute("products",          productService.getAllProducts())
        model.addAttribute("initialAmount",     initialAmount)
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
                             RedirectAttributes redirectAttributes) {
        try {
            transactionDetails.product = productService.getById(productId)
            transactionService.updateTransaction(
                id, transactionDetails, partyId, productId,
                initialAmount, useAdvanceEdit, advanceAmountEdit
            )
            redirectAttributes.addFlashAttribute("success", "Transaction updated successfully!")
        } catch (Exception e) {
            redirectAttributes.addFlashAttribute("error", e.message)
            return "redirect:/transactions/${id}/edit"
        }
        return "redirect:/transactions"
    }

    @GetMapping("/transactions/{id}/add-payment")
    String addPaymentForm(@PathVariable Long id, Model model) {
        def transaction = transactionService.getById(id)
        if (!transaction.fullyPaid) {
            model.addAttribute("transaction", transaction)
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
                      RedirectAttributes redirectAttributes) {
        try {
            BigDecimal finalAmount = useAdvancePayment ? advanceAmountPayment : paymentAmount
            String     finalMode   = useAdvancePayment ? "ADVANCE"            : paymentMode
            String     finalRemarks = useAdvancePayment ? "Paid from advance balance" : (remarks ?: "Additional payment")
            transactionService.addPaymentToTransaction(id, finalAmount, finalMode, referenceNumber ?: "", finalRemarks)
        } catch (Exception e) {
            redirectAttributes.addFlashAttribute("error", e.message)
            return "redirect:/transactions/${id}/add-payment"
        }
        return "redirect:/transactions"
    }

    @GetMapping("/transactions/{transactionId}/delete-payment/{paymentId}")
    String deletePayment(@PathVariable Long transactionId,
                         @PathVariable Long paymentId,
                         RedirectAttributes redirectAttributes) {
        try {
            transactionService.deletePayment(transactionId, paymentId)
        } catch (Exception e) {
            redirectAttributes.addFlashAttribute("error", e.message)
        }
        return "redirect:/transactions/${transactionId}/edit"
    }

    @PostMapping("/transactions/{id}/clear-payments")
    String clearAllPayments(@PathVariable Long id) {
        transactionService.clearAllPayments(id)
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
            def party   = partyService.getById(partyId)
            def payment = new CashPayment(
                party          : party,
                type           : PaymentType.valueOf(type),
                amount         : amount,
                paymentDate    : LocalDate.parse(paymentDate),
                paymentMode    : paymentMode,
                description    : description,
                referenceNumber: referenceNumber,
                remarks        : remarks
            )
            if (accountId) {
                payment.account = accountService.getById(accountId)
            }
            cashPaymentService.createCashPayment(payment)
        } catch (Exception e) {
            redirectAttributes.addFlashAttribute("error", e.message)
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

        LocalDate from, to
        switch (period) {
            case "today":   from = to = LocalDate.now(); break
            case "week":    from = LocalDate.now().minusDays(7);  to = LocalDate.now(); break
            case "quarter": from = LocalDate.now().minusDays(90); to = LocalDate.now(); break
            case "custom":
                from = fromDate ? LocalDate.parse(fromDate) : LocalDate.now().minusDays(30)
                to   = toDate   ? LocalDate.parse(toDate)   : LocalDate.now()
                break
            default: // month
                from = LocalDate.now().minusDays(30); to = LocalDate.now(); period = "month"
        }

        model.addAttribute("reportData", reportService.getEnhancedReports(from, to))
        model.addAttribute("period",     period)
        model.addAttribute("fromDate",   from.toString())
        model.addAttribute("toDate",     to.toString())
        return "reports"
    }

    @GetMapping("/daily-ledger")
    String dailyLedger(@RequestParam(required = false) String fromDate,
                       @RequestParam(required = false) String toDate,
                       Model model) {
        LocalDate from = fromDate ? LocalDate.parse(fromDate) : LocalDate.now()
        LocalDate to   = toDate   ? LocalDate.parse(toDate)   : LocalDate.now()
        model.addAttribute("ledger", reportService.getDailyLedger(from, to))
        return "daily-ledger"
    }

    @GetMapping("/daily-ledger/export")
    @ResponseBody
    ResponseEntity<String> exportDailyLedger(@RequestParam(required = false) String fromDate,
                                             @RequestParam(required = false) String toDate) {
        LocalDate from = fromDate ? LocalDate.parse(fromDate) : LocalDate.now()
        LocalDate to   = toDate   ? LocalDate.parse(toDate)   : LocalDate.now()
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
    }

    // ─── API (AJAX) ───────────────────────────────────────────────────────────

    @GetMapping("/api/parties/{id}/advance-balance")
    @ResponseBody
    Map getPartyAdvanceBalance(@PathVariable Long id) {
        [advanceBalance: partyService.getAdvanceBalance(id)]
    }

    @GetMapping("/api/products/{id}/stock")
    @ResponseBody
    Map getProductStock(@PathVariable Long id) {
        def product = productService.getById(id)
        [
            quantity   : inventoryService.getQuantity(product),
            unit       : product.unit,
            productName: product.name
        ]
    }

    @GetMapping("/api/transactions/{transactionId}/stock")
    @ResponseBody
    Map getAvailableStockForEdit(@PathVariable Long transactionId,
                                 @RequestParam(required = false) Long productId) {
        def transaction = transactionService.getById(transactionId)
        def product     = productId ? productService.getById(productId) : transaction.product
        return inventoryService.stockInfoForEdit(transactionId, product)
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
            accountService.createAccount(account)
            redirectAttributes.addFlashAttribute("success", "Account created successfully.")
        } catch (Exception e) {
            redirectAttributes.addFlashAttribute("error", e.message)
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
            accountService.updateAccount(id, details)
            redirectAttributes.addFlashAttribute("success", "Account updated successfully.")
        } catch (Exception e) {
            redirectAttributes.addFlashAttribute("error", e.message)
        }
        return "redirect:/accounts"
    }

    // ─── EXPENSES ────────────────────────────────────────────────────────────

    @GetMapping("/expenses")
    String expenses(Model model) {
        def all = expenseService.getAllExpenses()
        BigDecimal total         = all.sum { it.amount } ?: 0.0
        BigDecimal ownerDrawings = all.findAll { it.category == "OWNER_DRAWING" }.sum { it.amount } ?: 0.0
        model.addAttribute("expenses",             all)
        model.addAttribute("totalExpenses",        total)
        model.addAttribute("totalOwnerDrawings",   ownerDrawings)
        model.addAttribute("totalBusinessExpenses", total - ownerDrawings)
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
                         @RequestParam(required = false) Long accountId,
                         RedirectAttributes redirectAttributes) {
        try {
            def expense = new Expense(
                expenseDate : LocalDate.parse(expenseDate),
                amount      : amount,
                category    : category,
                description : description,
                paidTo      : paidTo
            )
            if (accountId) {
                expense.account = accountService.getById(accountId)
            }
            expenseService.createExpense(expense)
        } catch (Exception e) {
            redirectAttributes.addFlashAttribute("error", e.message)
            return "redirect:/expenses/new"
        }
        return "redirect:/expenses"
    }

    @GetMapping("/expenses/{id}/delete")
    String deleteExpense(@PathVariable Long id, RedirectAttributes redirectAttributes) {
        try {
            expenseService.deleteExpense(id)
            redirectAttributes.addFlashAttribute("success", "Expense deleted.")
        } catch (Exception e) {
            redirectAttributes.addFlashAttribute("error", e.message)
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
            def settings = new FirmSettings(
                firmName           : firmName,
                ownerName          : ownerName ?: "",
                financialYearStart : financialYearStart ? LocalDate.parse(financialYearStart) : LocalDate.now().withMonth(4).withDayOfMonth(1)
            )
            firmSettingsService.saveSettings(settings)
            redirectAttributes.addFlashAttribute("success", "Settings saved successfully.")
        } catch (Exception e) {
            redirectAttributes.addFlashAttribute("error", e.message)
        }
        return "redirect:/settings"
    }
}
