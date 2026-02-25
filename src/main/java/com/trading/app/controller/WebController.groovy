package com.trading.app.controller

import com.trading.app.entity.*
import com.trading.app.repository.*
import com.trading.app.service.*
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Controller
import org.springframework.transaction.annotation.Transactional
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.mvc.support.RedirectAttributes

import java.time.LocalDate

@Controller
class WebController {

    @Autowired PartyService partyService
    @Autowired ProductService productService
    @Autowired TransactionService transactionService
    @Autowired CashPaymentService cashPaymentService
    @Autowired ReportService reportService
    @Autowired PartyRepository partyRepository
    @Autowired ProductRepository productRepository
    @Autowired InventoryRepository inventoryRepository
    @Autowired TransactionRepository transactionRepository
    @Autowired CashPaymentRepository cashPaymentRepository
    @Autowired PaymentHistoryRepository paymentHistoryRepository


    // Dashboard
@GetMapping("/")
String dashboard(Model model) {
    try {
        def parties = partyService.getAllParties()
        def products = productService.getAllProducts()
        def inventory = inventoryRepository.findAll()
        def todayTransactions = transactionRepository.findByTransactionDateBetween(LocalDate.now(), LocalDate.now())

        // Recalculate recent parties balances
        def recentParties = parties.take(5).collect { party ->
            def netPosition = partyService.calculateNetPosition(party.id)

            // Use same logic as parties page
            party.currentBalance = netPosition.netOutstanding ?: 0.0
            party.advanceBalance = netPosition.advanceBalance ?: 0.0

            return party
        }

        def totalStockValue = inventory.sum { it.quantity * it.averagePrice } ?: 0.0

        model.addAttribute("totalParties", parties.size())
        model.addAttribute("totalProducts", products.size())
        model.addAttribute("totalStockValue", totalStockValue)
        model.addAttribute("todayTransactions", todayTransactions.size())
        model.addAttribute("recentParties", recentParties)
        model.addAttribute("stockItems", inventory)

        return "dashboard"
    } catch (Exception e) {
        e.printStackTrace()
        model.addAttribute("totalParties", 0)
        model.addAttribute("totalProducts", 0)
        model.addAttribute("totalStockValue", 0)
        model.addAttribute("todayTransactions", 0)
        model.addAttribute("recentParties", [])
        model.addAttribute("stockItems", [])
        return "dashboard"
    }
}
    // Parties
@GetMapping("/parties")
String parties(Model model) {
    def parties = partyService.getAllParties()

    // Recalculate balances for all parties (transaction dues only)
    parties.each { party ->
        def finalData = partyService.calculateNetPosition(party.id)
        party.currentBalance = finalData.netOutstanding ?: 0.0
        party.advanceBalance = finalData.advanceBalance ?: 0.0
    }

    model.addAttribute("parties", parties)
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

    // Products
    @GetMapping("/products")
    String products(Model model) {
        try {
            def products = productService.getAllProducts()
            model.addAttribute("products", products)
            return "products"
        } catch (Exception e) {
            e.printStackTrace()
            model.addAttribute("products", [])
            return "products"
        }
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
        def product = productRepository.findById(id).orElse(null)
        if (product) {
            model.addAttribute("product", product)
            return "product-form"
        }
        return "redirect:/products"
    }

    @PostMapping("/products/{id}")
    String updateProduct(@PathVariable Long id, @ModelAttribute Product productDetails) {
        def product = productRepository.findById(id).orElse(null)
        if (product) {
            product.name = productDetails.name
            product.grade = productDetails.grade
            product.unit = productDetails.unit
            productRepository.save(product)
        }
        return "redirect:/products"
    }

    @GetMapping("/products/{id}/delete")
    String deleteProduct(@PathVariable Long id) {
        productRepository.deleteById(id)
        return "redirect:/products"
    }

    // Transactions
    @GetMapping("/transactions")
    String transactions(Model model) {
        try {
            def transactions = transactionService.getAllTransactions()
            model.addAttribute("transactions", transactions)
            return "transactions"
        } catch (Exception e) {
            e.printStackTrace()
            println "=== DEBUG: Error in transactions method: ${e.message} ==="
            model.addAttribute("transactions", [])
            return "transactions"
        }
    }

    @GetMapping("/transactions/new")
    String newTransactionForm(Model model, @RequestParam(required = false) Long partyId) {
        def parties = partyService.getAllParties()
        def products = productService.getAllProducts()

        model.addAttribute("transaction", new Transaction())
        model.addAttribute("parties", parties)
        model.addAttribute("products", products)
        model.addAttribute("selectedPartyId", partyId)

        // Set default transaction type based on selected party
        if (partyId != null) {
            def party = partyRepository.findById(partyId).orElse(null)
            if (party != null) {
                if ("SUPPLIER".equals(party.type)) {
                    model.addAttribute("defaultType", "PURCHASE")
                } else if ("BUYER".equals(party.type)) {
                    model.addAttribute("defaultType", "SALE")
                }
            }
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
                             @RequestParam(required = false, defaultValue = "0") BigDecimal advanceAmount) {

        // === INPUT LOGGING ===
        println "\n=== [CREATE TRANSACTION INPUT] ==="
        println "partyId: ${partyId}"
        println "productId: ${productId}"
        println "type: ${type}"
        println "paidAmount: ${paidAmount}"
        println "useAdvance: ${useAdvance}"
        println "advanceAmount: ${advanceAmount}"
        println "transaction.quantity: ${transaction.quantity}"
        println "transaction.rate: ${transaction.rate}"
        println "transaction.invoiceNumber: ${transaction.invoiceNumber}"
        println "===============================\n"

        try {
            def party = partyRepository.findById(partyId).orElse(null)
            def product = productRepository.findById(productId).orElse(null)

            if (party && product) {
                // Log party advance balance BEFORE
                println ">>> Party [${party.name}] Advance Balance BEFORE: ${party.advanceBalance}"

                transaction.party = party
                transaction.product = product
                transaction.transactionDate = LocalDate.now()
                transaction.paidAmount = paidAmount ?: 0.0

                if (type != null && !type.isEmpty()) {
                    transaction.type = type
                } else if ("SUPPLIER".equals(party.type)) {
                    transaction.type = "PURCHASE"
                } else if ("BUYER".equals(party.type)) {
                    transaction.type = "SALE"
                }

                BigDecimal finalAdvanceAmount = (useAdvance && advanceAmount > 0) ? advanceAmount : 0.0
                println ">>> Calling service with finalAdvanceAmount: ${finalAdvanceAmount}"

                transactionService.createTransaction(transaction, finalAdvanceAmount)

                // Log party advance balance AFTER
                def updatedParty = partyRepository.findById(partyId).orElse(null)
                println ">>> Party [${updatedParty.name}] Advance Balance AFTER: ${updatedParty.advanceBalance}"
                println ">>> Party Current Balance AFTER: ${updatedParty.currentBalance}"
            }
        } catch (Exception e) {
            println "!!! ERROR in createTransaction: ${e.message}"
            e.printStackTrace()
            return "redirect:/transactions/new?error=" + URLEncoder.encode(e.message, "UTF-8")
        }

        println "=== [CREATE TRANSACTION COMPLETE] ===\n"
        return "redirect:/transactions"
    }


    @GetMapping("/transactions/{id}/add-payment")
    String addPaymentForm(@PathVariable Long id, Model model) {
        def transaction = transactionService.getTransactionWithPaymentHistory(id)
        if (transaction && !transaction.fullyPaid) {
            model.addAttribute("transaction", transaction)
            return "transaction-payment-form"
        }
        return "redirect:/transactions"
    }

@PostMapping("/transactions/{id}/add-payment")
String addPayment(@PathVariable Long id,
                  @RequestParam BigDecimal paymentAmount,
                  @RequestParam String paymentMode,
                  @RequestParam(required = false) String paymentDate,
                  @RequestParam(required = false) String referenceNumber,
                  @RequestParam(required = false) String remarks,
                  @RequestParam(required = false, defaultValue = "false") Boolean useAdvancePayment,
                  @RequestParam(required = false, defaultValue = "0") BigDecimal advanceAmountPayment) {

    try {
        // Use advance amount if advance payment is enabled
        BigDecimal finalPaymentAmount = useAdvancePayment ? advanceAmountPayment : paymentAmount
        String finalPaymentMode = useAdvancePayment ? "ADVANCE" : paymentMode
        String finalRemarks = useAdvancePayment ? "Paid from advance balance" : (remarks ?: "Additional payment")

        // Process the payment
        transactionService.addPaymentToTransaction(
            id,
            finalPaymentAmount,
            finalPaymentMode,
            referenceNumber ?: "",
            finalRemarks
        )

        // Update party advance balance if using advance
        if (useAdvancePayment && advanceAmountPayment > 0) {
            def transaction = transactionRepository.findById(id).orElse(null)
            if (transaction) {
                def party = transaction.party
//                if (transaction.type == "PURCHASE") {
//                    party.advanceBalance += advanceAmountPayment
//                } else {
//                    party.advanceBalance -= advanceAmountPayment
//                }
                cashPaymentService.adjustAdvanceBalance(party, transaction.type, advanceAmountPayment, true)
                party.lastUpdated = new Date()
                partyRepository.save(party)
            }
        }

        return "redirect:/transactions"
    } catch (Exception e) {
        e.printStackTrace()
        return "redirect:/transactions/" + id + "/add-payment?error=" + URLEncoder.encode(e.message, "UTF-8")
    }
}


    // Cash Payments
    @GetMapping("/cash-payments")
    String cashPayments(Model model) {
        def payments = cashPaymentRepository.findAllByOrderByPaymentDateDesc()
        model.addAttribute("payments", payments)
        return "cash-payments"
    }

    @GetMapping("/cash-payments/new")
    String newCashPaymentForm(Model model, @RequestParam(required = false) Long partyId) {
        def parties = partyService.getAllParties()
        model.addAttribute("payment", new CashPayment())
        model.addAttribute("parties", parties)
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
                           @RequestParam(required = false) String remarks) {

        def party = partyRepository.findById(partyId).orElse(null)
        if (party) {
            def payment = new CashPayment(
                party: party,
                type: PaymentType.valueOf(type),
                amount: amount,
                paymentDate: LocalDate.parse(paymentDate),
                paymentMode: paymentMode,
                description: description,
                referenceNumber: referenceNumber,
                remarks: remarks
            )
            cashPaymentService.createCashPayment(payment)
        }

        return "redirect:/cash-payments"
    }

    // Net Position
@GetMapping("/parties/{id}/summary")
String partySummary(@PathVariable Long id, Model model) {

    def party = partyRepository.findById(id)
            .orElseThrow { new RuntimeException("Party not found") }

    def summary = partyService.getPartySummary(party.id)

    model.addAttribute("summary", summary)

    return "party-summary"
}

    // Add these methods to your WebController
@GetMapping("/transactions/{id}/edit")
String editTransactionForm(@PathVariable Long id, Model model) {

    def transaction = transactionRepository.findById(id)
            .orElseThrow { new RuntimeException("Transaction not found") }

    def parties = partyService.getAllParties()
    def products = productService.getAllProducts()

    BigDecimal initialAmount = 0.0
    BigDecimal existingAdvanceUsed = 0.0

    if (transaction.paymentHistory) {

        def initialPayment = transaction.paymentHistory.find {
            it.remarks == "Initial payment"
        }

        def advancePayment = transaction.paymentHistory.find {
            it.paymentMode == "ADVANCE"
        }

        initialAmount = initialPayment?.amount ?: 0.0
        existingAdvanceUsed = advancePayment?.amount ?: 0.0
    }

    model.addAttribute("transaction", transaction)
    model.addAttribute("parties", parties)
    model.addAttribute("products", products)
    model.addAttribute("initialAmount", initialAmount)
    model.addAttribute("existingAdvanceUsed", existingAdvanceUsed)

    return "transaction-edit-form"
}

// In WebController.groovy, replace the updateTransaction method:
    @PostMapping("/transactions/{id}/edit")
    String updateTransaction(@PathVariable Long id,
                             @ModelAttribute Transaction transactionDetails,
                             @RequestParam Long partyId,
                             @RequestParam Long productId,
                             @RequestParam(required = false) BigDecimal initialAmount,
                             @RequestParam(required = false) Boolean useAdvanceEdit,
                             @RequestParam(required = false) BigDecimal advanceAmountEdit,
                             RedirectAttributes redirectAttributes) {

        // === INPUT LOGGING ===
        println "\n=== [EDIT TRANSACTION INPUT] ==="
        println "transactionId: ${id}"
        println "partyId: ${partyId}"
        println "productId: ${productId}"
        println "initialAmount: ${initialAmount}"
        println "useAdvanceEdit: ${useAdvanceEdit}"
        println "advanceAmountEdit: ${advanceAmountEdit}"
        println "new quantity: ${transactionDetails.quantity}"
        println "new rate: ${transactionDetails.rate}"
        println "new type: ${transactionDetails.type}"
        println "===============================\n"

        try {
            // Get existing transaction to log old values
            def existingTxn = transactionRepository.findById(id).orElse(null)
            if (existingTxn) {
                println ">>> EXISTING TRANSACTION VALUES:"
                println "    Old quantity: ${existingTxn.quantity}"
                println "    Old rate: ${existingTxn.rate}"
                println "    Old type: ${existingTxn.type}"

                // Log existing advance payment if any
                def existingAdvance = existingTxn.paymentHistory?.find { it.paymentMode == "ADVANCE" }
                if (existingAdvance) {
                    println "    Existing advance amount: ${existingAdvance.amount}"
                } else {
                    println "    No existing advance payment"
                }
            }

            // Log party advance balance BEFORE
            def party = partyRepository.findById(partyId).orElse(null)
            if (party) {
                println ">>> Party [${party.name}] Advance Balance BEFORE edit: ${party.advanceBalance}"
            }

            transactionService.updateTransactionFull(
                    id,
                    transactionDetails,
                    partyId,
                    productId,
                    initialAmount,
                    useAdvanceEdit,
                    advanceAmountEdit
            )

            // Log party advance balance AFTER
            def updatedParty = partyRepository.findById(partyId).orElse(null)
            if (updatedParty) {
                println ">>> Party [${updatedParty.name}] Advance Balance AFTER edit: ${updatedParty.advanceBalance}"
            }

            redirectAttributes.addFlashAttribute("success", "Transaction updated successfully!")

        } catch (Exception e) {
            println "!!! ERROR in updateTransaction: ${e.message}"
            e.printStackTrace()
            redirectAttributes.addFlashAttribute("error", e.message)
            return "redirect:/transactions/" + id + "/edit"
        }

        println "=== [EDIT TRANSACTION COMPLETE] ===\n"
        return "redirect:/transactions"
    }

    // Reports
@GetMapping("/reports")
String reports(Model model,
              @RequestParam(required = false) String fromDate,
              @RequestParam(required = false) String toDate,
              @RequestParam(required = false, defaultValue = "month") String period) {

    LocalDate from, to

    // Smart period selection
    if ("today".equals(period)) {
        from = to = LocalDate.now()
    } else if ("week".equals(period)) {
        from = LocalDate.now().minusDays(7)
        to = LocalDate.now()
    } else if ("month".equals(period)) {
        from = LocalDate.now().minusDays(30)
        to = LocalDate.now()
    } else if ("quarter".equals(period)) {
        from = LocalDate.now().minusDays(90)
        to = LocalDate.now()
    } else if ("custom".equals(period)) {
         if (fromDate != null && toDate != null) {
            from = LocalDate.parse(fromDate)
            to = LocalDate.parse(toDate)
        } else {
            // just show form, no data yet
            from = LocalDate.now().minusDays(30)
            to = LocalDate.now()
        }
    } else {
        // Default: last 30 days
        from = LocalDate.now().minusDays(30)
        to = LocalDate.now()
        period = "month"
    }

    def reportData = reportService.getEnhancedReports(from, to)
    model.addAttribute("reportData", reportData)
    model.addAttribute("period", period)
    model.addAttribute("fromDate", from.toString())
    model.addAttribute("toDate", to.toString())

    return "reports"
}

    // Enhanced Inventory with product-wise view
    @GetMapping("/inventory")
    String inventory(Model model) {
        try {
            def stockData = productService.getProductWiseStockSummary()
            model.addAttribute("inventory", stockData.stockSummary)
            model.addAttribute("totalValue", stockData.totalValue)
            model.addAttribute("totalQuantity", stockData.totalQuantity)
            model.addAttribute("totalProducts", stockData.totalProducts)

            return "inventory"
        } catch (Exception e) {
            e.printStackTrace()
            model.addAttribute("inventory", [])
            model.addAttribute("totalValue", 0)
            model.addAttribute("totalQuantity", 0)
            model.addAttribute("totalProducts", 0)
            return "inventory"
        }
    }

    // Party Transaction Details
@GetMapping("/parties/{id}/history")
String partyHistory(@PathVariable Long id, Model model) {

    def ledger = partyService.getPartyLedger(id)
    model.addAttribute("ledger", ledger)

    return "party-history"
}


    @GetMapping("/transactions/{transactionId}/delete-payment/{paymentId}")
    @Transactional
    String deletePayment(@PathVariable Long transactionId,
                         @PathVariable Long paymentId) {

        def payment = paymentHistoryRepository.findById(paymentId)
                .orElseThrow { new RuntimeException("Payment not found") }

        def transaction = payment.transaction
        def party = transaction.party

        println "=== DELETING PAYMENT ==="
        println "Payment Mode: ${payment.paymentMode}"
        println "Amount: ${payment.amount}"
        println "Transaction Type: ${transaction.type}"

        // 1️⃣ Reverse accounting effect BEFORE delete
        if (payment.paymentMode == "ADVANCE") {

            cashPaymentService.adjustAdvanceBalance(
                    party,
                    transaction.type,
                    payment.amount,
                    true,
                    true  // This should be isReversal=true
            )

        } else if (payment.paymentMode == "CASH") {

            if (transaction.type == "PURCHASE") {
                party.currentBalance += payment.amount
            } else if (transaction.type == "SALE") {
                party.currentBalance -= payment.amount
            }
        }

        partyRepository.save(party)

        // 2️⃣ REMOVE from transaction collection FIRST
        transaction.paymentHistory.remove(payment)

        // 4️⃣ Recalculate transaction
        transaction.updatePaymentState()
        transactionRepository.save(transaction)

        return "redirect:/transactions/" + transactionId + "/edit"
    }




    @PostMapping("/transactions/{id}/clear-payments")
    String clearAllPayments(@PathVariable Long id) {
        transactionService.clearAllPayments(id)
        return "redirect:/transactions/" + id + "/edit"
    }


@GetMapping("/api/parties/{id}/advance-balance")
@ResponseBody
Map getPartyAdvanceBalance(@PathVariable Long id) {
    def party = partyRepository.findById(id).orElse(null)
    if (party) {
        return [advanceBalance: party.advanceBalance ?: 0.0]
    }
    return [advanceBalance: 0.0]
}

// Add this API endpoint
@GetMapping("/api/products/{id}/stock")
@ResponseBody
Map getProductStock(@PathVariable Long id) {
    def product = productRepository.findById(id).orElse(null)
    def inventory = inventoryRepository.findByProduct(product)

    return [
        quantity: inventory?.quantity ?: 0.0,
        unit: product?.unit ?: 'KG',
        productName: product?.name ?: 'Unknown'
    ]
}


@GetMapping("/api/transactions/{transactionId}/stock")
@ResponseBody
Map getAvailableStockForEdit(@PathVariable Long transactionId,
                           @RequestParam(required = false) Long productId,
                           @RequestParam(required = false) BigDecimal editQuantity) {

    def transaction = transactionRepository.findById(transactionId).orElse(null)
    def product = productId ? productRepository.findById(productId).orElse(null) : transaction?.product

    if (!product) {
        return [quantity: 0.0, unit: 'KG', availableForEdit: 0.0, existingTransactionQty: 0.0, maxAllowedQuantity: 0.0]
    }

    def inventory = inventoryRepository.findByProduct(product)
    BigDecimal physicalStock = inventory?.quantity ?: 0.0
    BigDecimal existingTransactionQty = transaction?.quantity ?: 0.0

    // CORRECTED CALCULATION for EDIT MODE
    BigDecimal maxAllowedQuantity = null
    String breakdown = ""
    BigDecimal totalOtherSales = 0.0
    String userMessage = ""

    if (transaction?.type == "SALE") {
        // Get ALL sale transactions for this product (excluding the one being edited)
        def allSalesTransactions = transactionRepository.findByProductIdAndType(product.id, "SALE")
        totalOtherSales = allSalesTransactions.findAll {
            it.id != null && transaction.id != null && it.id != transaction.id
        }.sum { it.quantity } ?: 0.0

        // CORRECTED: Get ALL purchase transactions to calculate total stock
        def allPurchases = transactionRepository.findByProductIdAndType(product.id, "PURCHASE")
        BigDecimal totalPurchases = allPurchases.sum { it.quantity } ?: 0.0

        // CORRECTED: Total stock if no sales = Total purchases
        BigDecimal totalStockIfNoSales = totalPurchases

        // Maximum for this transaction = Total purchases - Other committed sales
        maxAllowedQuantity = totalStockIfNoSales - totalOtherSales

        breakdown = "(Total Purchases: ${totalPurchases} - Other Sales: ${totalOtherSales})"

        // Ensure it doesn't go below 0
        if (maxAllowedQuantity < 0) {
            maxAllowedQuantity = 0.0
            userMessage = "Warning: Total committed sales exceed available stock. Maximum you can set: 0 ${product.unit}"
        } else {
            userMessage = "You can edit up to: ${maxAllowedQuantity} ${product.unit}"
        }
    }

    return [
            quantity              : physicalStock,
            unit                  : product.unit,
            availableForEdit      : maxAllowedQuantity,
            existingTransactionQty: existingTransactionQty,
            currentStock          : physicalStock,
            maxAllowedQuantity    : maxAllowedQuantity,
            breakdown             : breakdown,
            totalOtherSales       : totalOtherSales,
            userMessage           : userMessage,
            canEdit               : maxAllowedQuantity != null && maxAllowedQuantity > 0
    ]
}


    @GetMapping("/api/parties/{id}/available-advance")
    @ResponseBody
    Map getAvailableAdvance(@PathVariable Long id,
                            @RequestParam String transactionType,
                            @RequestParam(required = false) BigDecimal dueAmount,
                            @RequestParam(required = false) Long transactionId){

        // === API REQUEST LOGGING ===
        println "\n>>> [API] getAvailableAdvance called with:"
        println "    partyId: ${id}"
        println "    transactionType: ${transactionType}"
        println "    dueAmount: ${dueAmount}"
        println "    transactionId: ${transactionId}"

        def party = partyRepository.findById(id).orElse(null)
        if (party) {
            println "    Party advance balance: ${party.advanceBalance}"
        }

        try {
            def result = cashPaymentService.calculateAvailableAdvance(id, dueAmount, transactionType, transactionId)
            println "    API Response: ${result}"
            println "<<< [API] Response sent\n"
            return result
        } catch (Exception e) {
            println "!!! API Error: ${e.message}"
            return [availableAdvance: 0.0, maxAdvance: 0.0, error: e.message]
        }
    }

@GetMapping("/transactions/{transactionId}/delete-advance-payment/{paymentId}")
String deleteAdvancePayment(@PathVariable Long transactionId, @PathVariable Long paymentId, RedirectAttributes redirectAttributes) {
    try {
        def payment = paymentHistoryRepository.findById(paymentId).orElse(null)

        if (payment && "ADVANCE".equals(payment.paymentMode)) {
            // Get transaction and party
            def transaction = transactionRepository.findById(transactionId).orElse(null)

            if (transaction) {
                def party = transaction.party

                // Reverse the advance balance adjustment
//                if (transaction.type == "PURCHASE") {
//                    party.advanceBalance -= payment.amount
//                } else {
//                    party.advanceBalance += payment.amount
//                }
                cashPaymentService.adjustAdvanceBalance(party, transaction.type, payment.amount, false) // reverse usage
                party.lastUpdated = new Date()
                partyRepository.save(party)

                // Delete the payment
                paymentHistoryRepository.deleteById(paymentId)

                // Recalculate transaction state
                transaction.updatePaymentState()
                transactionRepository.save(transaction)

                redirectAttributes.addFlashAttribute("success", "Advance payment deleted successfully!")
            }
        } else {
            redirectAttributes.addFlashAttribute("error", "Cannot delete non-advance payment using this method")
        }

    } catch (Exception e) {
        e.printStackTrace()
        redirectAttributes.addFlashAttribute("error", "Error deleting advance payment: " + e.getMessage())
    }

    return "redirect:/transactions/" + transactionId + "/edit"
}

@GetMapping("/daily-ledger")
String dailyLedger(@RequestParam(required = false) String fromDate,
                   @RequestParam(required = false) String toDate,
                   Model model) {

    LocalDate from = fromDate ?
            LocalDate.parse(fromDate) :
            LocalDate.now()

    LocalDate to = toDate ?
            LocalDate.parse(toDate) :
            LocalDate.now()

    def ledger = reportService.getDailyLedger(from, to)

    model.addAttribute("ledger", ledger)

    return "daily-ledger"
}

}