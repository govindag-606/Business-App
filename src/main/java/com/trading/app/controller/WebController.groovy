package com.trading.app.controller

import com.trading.app.entity.Party
import com.trading.app.entity.Product
import com.trading.app.entity.Transaction
import com.trading.app.entity.CashPayment
import com.trading.app.entity.PaymentType
import com.trading.app.repository.*
import com.trading.app.service.TradingService
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.*

import java.time.LocalDate

@Controller
class WebController {

    @Autowired TradingService tradingService
    @Autowired PartyRepository partyRepository
    @Autowired ProductRepository productRepository
    @Autowired InventoryRepository inventoryRepository
    @Autowired TransactionRepository transactionRepository
    @Autowired CashPaymentRepository cashPaymentRepository

    // Dashboard
    @GetMapping("/")
    String dashboard(Model model) {
        try {
            def parties = tradingService.getAllParties()
            def products = tradingService.getAllProducts()
            def inventory = inventoryRepository.findAll()
            def todayTransactions = transactionRepository.findByTransactionDateBetween(LocalDate.now(), LocalDate.now())

            def totalStockValue = inventory.sum { it.quantity * it.averagePrice } ?: 0.0

            model.addAttribute("totalParties", parties.size())
            model.addAttribute("totalProducts", products.size())
            model.addAttribute("totalStockValue", totalStockValue)
            model.addAttribute("todayTransactions", todayTransactions.size())
            model.addAttribute("recentParties", parties.take(5))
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
        def parties = tradingService.getAllParties()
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
        tradingService.createParty(party)
        return "redirect:/parties"
    }

    // Products
    @GetMapping("/products")
    String products(Model model) {
        try {
            def products = tradingService.getAllProducts()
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
        tradingService.createProduct(product)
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
            def transactions = tradingService.getAllTransactions()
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
        def parties = tradingService.getAllParties()
        def products = tradingService.getAllProducts()

        model.addAttribute("transaction", new Transaction())
        model.addAttribute("parties", parties)
        model.addAttribute("products", products)
        model.addAttribute("selectedPartyId", partyId)

        return "transaction-form"
    }

    @PostMapping("/transactions")
    String createTransaction(@ModelAttribute Transaction transaction,
                           @RequestParam Long partyId,
                           @RequestParam Long productId) {

        def party = partyRepository.findById(partyId).orElse(null)
        def product = productRepository.findById(productId).orElse(null)

        if (party && product) {
            transaction.party = party
            transaction.product = product
            transaction.transactionDate = LocalDate.now()
            tradingService.createTransaction(transaction)
        }

        return "redirect:/transactions"
    }

    @GetMapping("/transactions/{id}/add-payment")
    String addPaymentForm(@PathVariable Long id, Model model) {
        def transaction = transactionRepository.findById(id).orElse(null)
        if (transaction && !transaction.fullyPaid) {
            model.addAttribute("transaction", transaction)
            return "transaction-payment-form"
        }
        return "redirect:/transactions"
    }

    @PostMapping("/transactions/{id}/add-payment")
    String addPayment(@PathVariable Long id,
                      @RequestParam BigDecimal paymentAmount,
                      @RequestParam(required = false) String paymentDate,
                      @RequestParam(required = false) String remarks) {

        // Parse the date if provided, otherwise use today
        def paymentLocalDate = paymentDate ? LocalDate.parse(paymentDate) : LocalDate.now()

        tradingService.addPaymentToTransaction(id, paymentAmount)
        return "redirect:/transactions"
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
        def parties = tradingService.getAllParties()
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
            tradingService.createCashPayment(payment)
        }

        return "redirect:/cash-payments"
    }

    // Inventory
    @GetMapping("/inventory")
    String inventory(Model model) {
        try {
            def inventory = inventoryRepository.findAll()
            model.addAttribute("inventory", inventory)

            def totalValue = inventory.sum { it.quantity * it.averagePrice } ?: 0.0
            def totalQuantity = inventory.sum { it.quantity } ?: 0.0

            model.addAttribute("totalValue", totalValue)
            model.addAttribute("totalQuantity", totalQuantity)

            return "inventory"
        } catch (Exception e) {
            e.printStackTrace()
            model.addAttribute("inventory", [])
            model.addAttribute("totalValue", 0)
            model.addAttribute("totalQuantity", 0)
            return "inventory"
        }
    }

    // Reports
    @GetMapping("/reports")
    String reports(Model model) {
        try {
            def dailySummary = tradingService.getDailySummary()
            def stockSummary = tradingService.getStockSummary()

            model.addAttribute("dailySummary", dailySummary)
            model.addAttribute("stockSummary", stockSummary)

            return "reports"
        } catch (Exception e) {
            e.printStackTrace()
            model.addAttribute("dailySummary", [
                date: LocalDate.now(),
                totalSales: 0,
                totalPurchases: 0,
                netCashFlow: 0,
                transactionCount: 0
            ])
            model.addAttribute("stockSummary", [
                totalProducts: 0,
                totalQuantity: 0,
                totalValue: 0
            ])
            return "reports"
        }
    }

    // Net Position
    @GetMapping("/parties/{id}/net-position")
    String netPosition(@PathVariable Long id, Model model,
                      @RequestParam(required = false) String fromDate,
                      @RequestParam(required = false) String toDate) {

        def from = fromDate ? LocalDate.parse(fromDate) : LocalDate.now().minusDays(30)
        def to = toDate ? LocalDate.parse(toDate) : LocalDate.now()

        def netPosition = tradingService.calculateNetPosition(id, from, to)
        model.addAttribute("netPosition", netPosition)

        return "net-position"
    }
}