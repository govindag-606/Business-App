package com.trading.app.service

import com.trading.app.entity.*
import com.trading.app.repository.*
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

import java.time.LocalDate

@Service
@Transactional
class TradingService {

    @Autowired PartyRepository partyRepository
    @Autowired ProductRepository productRepository
    @Autowired TransactionRepository transactionRepository
    @Autowired InventoryRepository inventoryRepository
    @Autowired CashPaymentRepository cashPaymentRepository

    // Party operations
    Party createParty(Party party) {
        partyRepository.save(party)
    }

    List<Party> getAllParties() {
        partyRepository.findAll()
    }

    // Product operations
    Product createProduct(Product product) {
        productRepository.save(product)
    }

    List<Product> getAllProducts() {
        productRepository.findAll()
    }

    // Transaction operations
    Transaction createTransaction(Transaction transaction) {
        transaction.calculateAmount()

        // Update party balance - CORRECTED LOGIC
        def party = transaction.party
        if (transaction.type == "PURCHASE") {  // Use string comparison instead of enum
            // PURCHASE: We buy from supplier - we owe them money (positive balance for supplier)
            party.currentBalance += transaction.amount
        } else {
            // SALE: We sell to buyer - they owe us money (negative balance for buyer)
            party.currentBalance -= transaction.amount
        }
        party.lastUpdated = new Date()

        partyRepository.save(party)
        def savedTransaction = transactionRepository.save(transaction)

        // Update inventory
        updateInventory(transaction)

        return savedTransaction
    }

    private void updateInventory(Transaction transaction) {
        def inventory = inventoryRepository.findByProduct(transaction.product)
        if (!inventory) {
            inventory = new Inventory(product: transaction.product)
        }

        if (transaction.type == "PURCHASE") {  // Use string comparison
            inventory.quantity += transaction.quantity
            if (inventory.quantity > 0) {
                def totalValue = (inventory.quantity * inventory.averagePrice) + transaction.amount
                inventory.averagePrice = totalValue / inventory.quantity
            }
        } else {
            inventory.quantity -= transaction.quantity
        }

        inventory.lastUpdated = LocalDate.now()
        inventoryRepository.save(inventory)
    }

    // Get all transactions
    List<Transaction> getAllTransactions() {
        transactionRepository.findAllByOrderByTransactionDateDesc()
    }

    // Cash Payment methods
    CashPayment createCashPayment(CashPayment payment) {
        def party = payment.party

        println "=== DEBUG: Before payment ==="
        println "Party: ${party.name}, Current Balance: ${party.currentBalance}"
        println "Payment Type: ${payment.type}, Amount: ${payment.amount}"

        if (payment.type == PaymentType.RECEIVED) {
            // Buyer paid us - this REDUCES their debt (negative balance becomes less negative)
            party.currentBalance += payment.amount
            println "RECEIVED payment: Balance changed from ${party.currentBalance - payment.amount} to ${party.currentBalance}"
        } else {
            // We paid supplier - this REDUCES our debt to them (positive balance becomes less positive)
            party.currentBalance -= payment.amount
            println "PAID payment: Balance changed from ${party.currentBalance + payment.amount} to ${party.currentBalance}"
        }

        party.lastUpdated = new Date()
        partyRepository.save(party)

        println "=== DEBUG: After payment ==="
        println "Party: ${party.name}, New Balance: ${party.currentBalance}"

        cashPaymentRepository.save(payment)
    }

    // Enhanced net position calculation with cash payments (SINGLE VERSION)
    Map calculateNetPosition(Long partyId, LocalDate fromDate = LocalDate.now().minusDays(30),
                           LocalDate toDate = LocalDate.now()) {

        def party = partyRepository.findById(partyId).orElseThrow {
            new RuntimeException("Party not found with id: $partyId")
        }

        def transactions = transactionRepository.findByPartyIdAndTransactionDateBetween(partyId, fromDate, toDate)
        def cashPayments = cashPaymentRepository.findByPartyIdAndPaymentDateBetween(partyId, fromDate, toDate)

        def purchaseTotal = transactions.findAll { it.type == "PURCHASE" }  // Use string
                                      .sum { it.amount } ?: 0.0

        def saleTotal = transactions.findAll { it.type == "SALE" }  // Use string
                                  .sum { it.amount } ?: 0.0

        def cashReceived = cashPayments.findAll { it.type == PaymentType.RECEIVED }
                                     .sum { it.amount } ?: 0.0

        def cashPaid = cashPayments.findAll { it.type == PaymentType.PAID }
                                 .sum { it.amount } ?: 0.0

        // Net = (Sales + Cash Received) - (Purchases + Cash Paid)
        def netAmount = (saleTotal + cashReceived) - (purchaseTotal + cashPaid)
        def netQuantity = transactions.sum {
            it.type == "SALE" ? it.quantity : -it.quantity  // Use string
        } ?: 0.0

        return [
            party: party,
            period: "$fromDate to $toDate",
            purchaseTotal: purchaseTotal,
            saleTotal: saleTotal,
            cashReceived: cashReceived,
            cashPaid: cashPaid,
            netAmount: netAmount,
            netQuantity: netQuantity,
            transactionCount: transactions.size(),
            paymentCount: cashPayments.size()
        ]
    }

    // Report methods
    Map getDailySummary(LocalDate date = LocalDate.now()) {
        def transactions = transactionRepository.findByTransactionDateBetween(date, date)

        def dailySales = transactions.findAll { it.type == "SALE" }  // Use string
                                   .sum { it.amount } ?: 0.0

        def dailyPurchases = transactions.findAll { it.type == "PURCHASE" }  // Use string
                                       .sum { it.amount } ?: 0.0

        return [
            date: date,
            totalSales: dailySales,
            totalPurchases: dailyPurchases,
            netCashFlow: dailySales - dailyPurchases,
            transactionCount: transactions.size(),
            transactions: transactions
        ]
    }

    Map getStockSummary() {
        def inventory = inventoryRepository.findAll()
        def stockValue = inventory.sum { it.quantity * it.averagePrice } ?: 0.0

        return [
            totalProducts: inventory.size(),
            totalQuantity: inventory.sum { it.quantity } ?: 0.0,
            totalValue: stockValue,
            products: inventory
        ]
    }

    // Add payment to transaction
    void addPaymentToTransaction(Long transactionId, BigDecimal paymentAmount) {
        def transaction = transactionRepository.findById(transactionId).orElseThrow {
            new RuntimeException("Transaction not found with id: $transactionId")
        }

        transaction.addPayment(paymentAmount)
        transactionRepository.save(transaction)

        // Also update party balance - FIXED LOGIC
        def party = transaction.party
        if (transaction.type == "PURCHASE") {
            // We're paying supplier - this REDUCES our debt to them
            party.currentBalance -= paymentAmount
        } else {
            // Customer is paying us - this REDUCES their debt to us
            party.currentBalance += paymentAmount
        }
        party.lastUpdated = new Date()
        partyRepository.save(party)
    }
}