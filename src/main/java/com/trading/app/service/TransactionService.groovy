package com.trading.app.service

import com.trading.app.entity.*
import com.trading.app.repository.InventoryRepository
import com.trading.app.repository.PartyRepository
import com.trading.app.repository.PaymentHistoryRepository
import com.trading.app.repository.TransactionRepository
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

import java.time.LocalDate

@Service
@Transactional
class TransactionService {

    @Autowired TransactionRepository transactionRepository
    @Autowired PartyRepository partyRepository
    @Autowired InventoryRepository inventoryRepository
    @Autowired PaymentHistoryRepository paymentHistoryRepository
    @Autowired CashPaymentService cashPaymentService
    @Autowired PartyService partyService

@Transactional
Transaction createTransaction(Transaction transaction, BigDecimal advanceAmount = 0.0) {

    // Step 0: Validate stock availability for sales
    validateStockAvailability(transaction)

    // Step 1: Calculate basic amounts
    transaction.calculateAmount()
    def party = transaction.party

    // Step 2: Process INITIAL payment (always happens if paidAmount > 0)
    if (transaction.paidAmount > 0) {
        createInitialPayment(transaction, transaction.paidAmount)
    }

    // Step 3: Process ADVANCE payment (optional)
    if (advanceAmount > 0) {
        validateAndProcessAdvancePayment(transaction, party, advanceAmount)
    }

    // Step 4: Update final transaction state
    transaction.updatePaymentState()

    // Step 5: Update party balance
//    updatePartyBalance(transaction, party)
    partyService.recalculatePartyBalance(party.id)

    // Step 6: Save everything
    party.lastUpdated = new Date()
    partyRepository.save(party)
    def savedTransaction = transactionRepository.save(transaction)

    // Step 7: Update inventory
    updateInventory(transaction)

    return savedTransaction
}

private void createInitialPayment(Transaction transaction, BigDecimal initialAmount) {
    def initialPayment = new PaymentHistory(
        transaction: transaction,
        amount: initialAmount,
        paymentDate: transaction.transactionDate,
        paymentMode: "CASH",
        remarks: "Initial payment"
    )

    if (transaction.paymentHistory == null) {
        transaction.paymentHistory = []
    }
    transaction.paymentHistory.add(initialPayment)
}


private void validateAndProcessAdvancePayment(
        Transaction transaction,
        Party party,
        BigDecimal advanceAmount) {

    BigDecimal advanceBalance = party.advanceBalance ?: 0.0
    BigDecimal totalPaidWithoutAdvance =
        transaction.paymentHistory
            ?.findAll { it.paymentMode != "ADVANCE" }
            ?.sum { it.amount } ?: 0.0

    BigDecimal remainingDue = transaction.amount - totalPaidWithoutAdvance

    if (advanceAmount <= 0) {
        throw new RuntimeException("Advance amount must be greater than 0")
    }

    BigDecimal usableAdvance = 0.0

    if (transaction.type == "SALE") {

        // Can only use positive advance
        if (advanceBalance > 0) {
            usableAdvance = advanceBalance
        }

    } else if (transaction.type == "PURCHASE") {

        // Can only use negative advance
        if (advanceBalance < 0) {
            usableAdvance = advanceBalance.abs()
        }
    }

    BigDecimal maxAdvance = Math.min(usableAdvance, remainingDue)

    if (advanceAmount > maxAdvance) {
        throw new RuntimeException(
                "Advance amount cannot exceed usable advance or remaining due. " +
                "Maximum allowed: ₹${maxAdvance}"
        )
    }

    // 🔥 CORRECT SIGN UPDATE BASED ON TRANSACTION TYPE
//    if (transaction.type == "PURCHASE") {
//        // We are buying — reduce negative advance
//        party.advanceBalance += advanceAmount
//    } else {
//        // We are selling — reduce positive advance
//        party.advanceBalance -= advanceAmount
//    }

    cashPaymentService.adjustAdvanceBalance(party, transaction.type, advanceAmount, true)    // true = advance is being USED

    // Create payment record
    def advancePayment = new PaymentHistory(
            transaction: transaction,
            amount: advanceAmount,
            paymentDate: transaction.transactionDate,
            paymentMode: "ADVANCE",
            remarks: "Paid from advance balance"
    )

    transaction.paymentHistory.add(advancePayment)
}

private void updatePartyBalance(Transaction transaction, Party party) {
    // Reset and recalculate based ONLY on transaction amounts
    BigDecimal purchaseTotal = transactionRepository.findByPartyIdAndType(party.id, "PURCHASE")
        .sum { it.amount } ?: 0.0

    BigDecimal purchasePaid = transactionRepository.findByPartyIdAndType(party.id, "PURCHASE")
        .sum { it.paidAmount } ?: 0.0

    BigDecimal saleTotal = transactionRepository.findByPartyIdAndType(party.id, "SALE")
        .sum { it.amount } ?: 0.0

    BigDecimal salePaid = transactionRepository.findByPartyIdAndType(party.id, "SALE")
        .sum { it.paidAmount } ?: 0.0

    if (party.type == "SUPPLIER") {
        party.currentBalance = purchaseTotal - purchasePaid
    } else if (party.type == "BUYER") {
        party.currentBalance = saleTotal - salePaid
    } else { // BOTH
        party.currentBalance = (saleTotal - salePaid) - (purchaseTotal - purchasePaid)
    }
}

private void updateInventory(Transaction transaction) {
    def inventory = inventoryRepository.findByProduct(transaction.product)
    if (!inventory) {
        inventory = new Inventory(product: transaction.product, averagePrice: 0.0, quantity: 0.0)
    }

    println "=== DEBUG INVENTORY UPDATE ==="
    println "Before Update - Quantity: ${inventory.quantity}, Avg Price: ${inventory.averagePrice}"
    println "Transaction - Type: ${transaction.type}, Qty: ${transaction.quantity}, Rate: ${transaction.rate}"

    if (transaction.type == "PURCHASE") {
        // Calculate new average price using weighted average
        def currentTotalValue = inventory.quantity * inventory.averagePrice
        def newPurchaseValue = transaction.amount
        def newTotalQuantity = inventory.quantity + transaction.quantity

        if (newTotalQuantity > 0) {
            inventory.averagePrice = (currentTotalValue + newPurchaseValue) / newTotalQuantity
        } else {
            inventory.averagePrice = transaction.rate
        }
        inventory.quantity = newTotalQuantity
        println "After Purchase - Quantity: ${inventory.quantity}, Avg Price: ${inventory.averagePrice}"

    } else if (transaction.type == "SALE") {
        // For sales, reduce quantity but keep same average price
        BigDecimal oldQuantity = inventory.quantity
        inventory.quantity -= transaction.quantity
        println "After Sale - Old Qty: $oldQuantity, New Qty: ${inventory.quantity}"

        // Ensure quantity doesn't go negative
        if (inventory.quantity < 0) {
            println "WARNING: Stock going negative! Setting to 0."
            inventory.quantity = 0.0
            inventory.averagePrice = 0.0
        }
    }

    inventory.lastUpdated = LocalDate.now()
    inventoryRepository.save(inventory)
    println "=== INVENTORY SAVED ==="
}

List<Transaction> getAllTransactions() {
    def transactions = transactionRepository.findAllByOrderByTransactionDateDesc()

    // Ensure paidAmount is recalculated for each transaction
    transactions.each { transaction ->
        if (transaction.paymentHistory != null) {
            transaction.paymentHistory.size() // Force load payment history
            transaction.updatePaymentState() // Recalculate paidAmount
        }
    }
    return transactions
}

// In TransactionService.groovy, replace the addPaymentToTransaction method:

@Transactional
def addPaymentToTransaction(Long transactionId, BigDecimal paymentAmount,
                            String paymentMode = "CASH",
                            String referenceNumber = "",
                            String remarks = "") {

    Transaction transaction = transactionRepository.findById(transactionId)
        .orElseThrow { new RuntimeException("Transaction not found with id: $transactionId") }

    if (!paymentAmount || paymentAmount <= 0) {
        throw new RuntimeException("Payment amount must be greater than 0")
    }

    if (paymentAmount > transaction.dueAmount) {
        throw new RuntimeException("Payment amount cannot exceed due amount: ${transaction.dueAmount}")
    }

    // Create and save payment record first
    def payment = new PaymentHistory(
        transaction: transaction,
        amount: paymentAmount,
        paymentDate: LocalDate.now(),
        paymentMode: paymentMode,
        referenceNumber: referenceNumber,
        remarks: remarks ?: "Additional payment"
    )

    def savedPayment = paymentHistoryRepository.save(payment)

    // Update transaction's payment history
    if (transaction.paymentHistory == null) {
        transaction.paymentHistory = []
    }
    transaction.paymentHistory.add(savedPayment)

    // USE CENTRALIZED CALCULATION INSTEAD OF MANUAL UPDATE
    transaction.updatePaymentState()

    // Update party balance
    def party = transaction.party

//    if (transaction.type == "PURCHASE") {
//        party.currentBalance -= paymentAmount
//    } else {
//        party.currentBalance += paymentAmount
//    }
    partyService.recalculatePartyBalance(party.id)
    party.lastUpdated = new Date()
    partyRepository.save(party)

    return transactionRepository.save(transaction)
}

    // ===== TRANSACTION UPDATE METHOD =====
@Transactional
Transaction updateTransaction(Long transactionId, Map updatedValues,
                            BigDecimal oldQuantity, String oldType, Product oldProduct) {

    def existingTransaction = transactionRepository.findById(transactionId)
        .orElseThrow { new RuntimeException("Transaction not found with id: $transactionId") }

    println "=== SERVICE: UPDATE TRANSACTION ==="
    println "Transaction ID: ${existingTransaction.id}"
    println "Old Quantity: $oldQuantity, Old Type: $oldType"
    println "New Quantity: ${updatedValues.quantity}, New Type: ${updatedValues.type}"
    println "Old Product: ${oldProduct?.name}, New Product: ${updatedValues.product?.name}"

    // Check if quantity, type, or product actually changed
    boolean quantityChanged = !Objects.equals(updatedValues.quantity, oldQuantity)
    boolean typeChanged = !Objects.equals(updatedValues.type, oldType)
    boolean productChanged = !Objects.equals(updatedValues.product?.id, oldProduct?.id)

    boolean needsInventoryUpdate = quantityChanged || typeChanged || productChanged

    // Only validate if something that affects inventory changed
    if (needsInventoryUpdate) {
        // SIMPLE VALIDATION: For purchase reduction, ensure total purchases >= total sales
        if (updatedValues.type == "PURCHASE" && updatedValues.quantity < oldQuantity) {
            // Get ALL sales for this product
            def allSales = transactionRepository.findByProductIdAndType(oldProduct.id, "SALE")
            BigDecimal totalSales = allSales.sum { it.quantity } ?: 0.0

            // Get ALL other purchases (excluding the one being edited)
            def allPurchases = transactionRepository.findByProductIdAndType(oldProduct.id, "PURCHASE")
            BigDecimal otherPurchases = allPurchases.findAll {
                it.id != null && existingTransaction.id != null && it.id != existingTransaction.id
            }.sum { it.quantity } ?: 0.0

            // Calculate what total purchases would be after this edit
            BigDecimal newTotalPurchases = otherPurchases + updatedValues.quantity

            println "=== PURCHASE REDUCTION VALIDATION ==="
            println "Other Purchases: $otherPurchases"
            println "This Purchase (new): ${updatedValues.quantity}"
            println "Total Sales: $totalSales"
            println "New Total Purchases: $newTotalPurchases"

            // Simple rule: Total Purchases must be >= Total Sales
            if (newTotalPurchases < totalSales) {
                BigDecimal minRequired = totalSales - otherPurchases
                if (minRequired < 0) minRequired = 0.0

                String errorMessage = "Cannot reduce purchase quantity! Total purchases (${newTotalPurchases}) would be less than total sales (${totalSales}). Minimum purchase quantity required: ${minRequired}"

                throw new RuntimeException(errorMessage)
            }
        }

        // STEP 2: Validate stock availability for SALE transactions
        if (updatedValues.type == "SALE") {
            def tempTransaction = new Transaction(
                product: updatedValues.product ?: existingTransaction.product,
                quantity: updatedValues.quantity,
                type: updatedValues.type
            )
            validateStockAvailability(tempTransaction, oldQuantity)
        }
    }

    // Update the transaction first
    existingTransaction.quantity = updatedValues.quantity
    existingTransaction.rate = updatedValues.rate
    existingTransaction.type = updatedValues.type
    existingTransaction.invoiceNumber = updatedValues.invoiceNumber
    existingTransaction.vehicleNumber = updatedValues.vehicleNumber
    existingTransaction.remarks = updatedValues.remarks

    if (updatedValues.product?.id != oldProduct?.id) {
        existingTransaction.product = updatedValues.product
    }

    // Save transaction first
    def savedTransaction = transactionRepository.save(existingTransaction)

    // Only recalculate inventory if something changed that affects it
    if (needsInventoryUpdate) {
        if (productChanged && oldProduct != null) {
            // If product changed, recalculate both old and new products
            recalculateInventoryForProduct(oldProduct)
        }
        recalculateInventoryForProduct(savedTransaction.product)
    }

    println "=== SERVICE: UPDATE COMPLETED ==="
    println "Final Quantity: ${savedTransaction.quantity}"
    println "Inventory Update Required: $needsInventoryUpdate"

    return savedTransaction
}


private void recalculateInventoryForProduct(Product product) {
    def purchases = transactionRepository.findByProductIdAndType(product.id, "PURCHASE")
    def sales = transactionRepository.findByProductIdAndType(product.id, "SALE")

    BigDecimal totalQuantity = purchases.sum { it.quantity } ?: 0.0
    BigDecimal soldQuantity = sales.sum { it.quantity } ?: 0.0
    BigDecimal netQuantity = totalQuantity - soldQuantity

    // PREVENT NEGATIVE STOCK - if sales exceed purchases, cap at 0
    if (netQuantity < 0) {
        println "WARNING: Sales (${soldQuantity}) exceed purchases (${totalQuantity}) for product ${product.name}. Setting stock to 0."
        netQuantity = 0.0
    }

    // Calculate weighted average price from purchases only
    BigDecimal totalValue = purchases.sum { it.quantity * it.rate } ?: 0.0
    BigDecimal averagePrice = totalQuantity > 0 ? totalValue / totalQuantity : 0.0

    def inventory = inventoryRepository.findByProduct(product)
    if (!inventory) {
        inventory = new Inventory(product: product)
    }

    inventory.quantity = netQuantity
    inventory.averagePrice = averagePrice
    inventory.lastUpdated = LocalDate.now()

    inventoryRepository.save(inventory)

    println "=== INVENTORY RECALCULATED ==="
    println "Product: ${product.name}"
    println "Total Purchases: $totalQuantity, Total Sales: $soldQuantity"
    println "Net Quantity: $netQuantity, Avg Price: $averagePrice"
    println "Inventory ID: ${inventory.id}"
}

    // ===== GET TRANSACTION WITH PAYMENT HISTORY =====

    def getTransactionWithPaymentHistory(Long transactionId) {
        def transaction = transactionRepository.findById(transactionId)
            .orElseThrow { new RuntimeException("Transaction not found with id: $transactionId") }

        // Force loading of payment history
        if (transaction.paymentHistory != null) {
            transaction.paymentHistory.size()
            // CRITICAL: Recalculate paidAmount from payment history
            transaction.updatePaymentState()
        }
        return transaction
    }

// In TransactionService.groovy, replace the clearAllPayments method:

@Transactional
def clearAllPayments(Long transactionId) {
    Transaction transaction = transactionRepository.findById(transactionId)
        .orElseThrow { new RuntimeException("Transaction not found with id: $transactionId") }

    // Clear all payment history
    if (transaction.paymentHistory != null && !transaction.paymentHistory.empty) {
        paymentHistoryRepository.deleteAll(transaction.paymentHistory)
        transaction.paymentHistory.clear()
    }

    // USE CENTRALIZED CALCULATION INSTEAD OF MANUAL RESET
    transaction.calculateAmount()

    return transactionRepository.save(transaction)
}

private void validateStockAvailability(Transaction transaction, BigDecimal oldQuantity = null) {
    // ONLY validate stock for SALE transactions
    if (transaction.type == "SALE") {
        def inventory = inventoryRepository.findByProduct(transaction.product)
        BigDecimal physicalStock = inventory?.quantity ?: 0.0

        println "=== CORRECT STOCK VALIDATION ==="
        println "Product: ${transaction.product.name}"
        println "Physical Stock: $physicalStock"
        println "Old Transaction Quantity: $oldQuantity"
        println "Requested New Quantity: ${transaction.quantity}"

        if (oldQuantity != null) {
    // EDIT MODE: We're editing an existing sale transaction
    // Get ALL sale transactions for this product (including the one being edited)
    def allSales = transactionRepository.findByProductIdAndType(transaction.product.id, "SALE")

    // CORRECTED: Calculate total sales EXCLUDING the transaction being edited
    BigDecimal totalOtherSales = allSales.findAll {
        it.id != null && oldQuantity != null && it.id != transaction.id
    }.sum { it.quantity } ?: 0.0

    // CORRECTED: Get ALL purchase transactions to calculate total stock
    def allPurchases = transactionRepository.findByProductIdAndType(transaction.product.id, "PURCHASE")
    BigDecimal totalPurchases = allPurchases.sum { it.quantity } ?: 0.0

    // CORRECTED: Total stock if we remove ALL sales = Total purchases
    BigDecimal totalStockIfNoSales = totalPurchases

    // Available stock = Total stock if no sales - Other committed sales (EXCLUDING current transaction)
    BigDecimal availableStock = totalStockIfNoSales - totalOtherSales

    println "=== DEBUG STOCK CALCULATION ==="
    println "Total Purchases: $totalPurchases"
    println "Total Stock If No Sales: $totalStockIfNoSales"
    println "Other Committed Sales (excluding this): $totalOtherSales"
    println "Available Stock: $availableStock (Total Stock: $totalStockIfNoSales - Others: $totalOtherSales)"

    // Ensure available stock doesn't go below 0
    if (availableStock < 0) {
        availableStock = 0.0
    }

    // Calculate maximum allowed for better error message
    BigDecimal maxAllowed = availableStock

    if (transaction.quantity > maxAllowed) {
        // USER-FRIENDLY ERROR MESSAGE
        String errorMessage
        if (maxAllowed == 0) {
            errorMessage = "Cannot edit this sale! Total committed sales (${totalOtherSales} ${transaction.product.unit}) already exceed available stock. You need to either: 1) Increase purchase quantity, or 2) Reduce other sale transactions first."
        } else {
            errorMessage = "Insufficient stock! Maximum allowed for this edit: ${maxAllowed} ${transaction.product.unit}. Current stock situation: Total Purchases (${totalPurchases}) - Other Sales (${totalOtherSales}) = ${availableStock} ${transaction.product.unit} available."
        }
        throw new RuntimeException(errorMessage)
    }
}
        else {
                    // NEW TRANSACTION mode - SIMPLE VALIDATION
                    // Physical stock already reflects ALL existing sales
                    // So available stock = current physical stock

                    println "Available Stock: $physicalStock (Current Physical Stock)"

                    if (transaction.quantity > physicalStock) {
                        throw new RuntimeException("Insufficient stock! Maximum allowed: ${physicalStock} ${transaction.product.unit} (Current Physical Stock), Requested: ${transaction.quantity} ${transaction.product.unit}")
                    }
                }

        println "=== VALIDATION PASSED ==="
    }
}

@Transactional
Transaction updateTransactionFull(
        Long transactionId, Transaction transactionDetails, Long partyId, Long productId,
        BigDecimal initialAmount, Boolean useAdvanceEdit, BigDecimal advanceAmountEdit
) {

    def transaction = transactionRepository.findById(transactionId)
            .orElseThrow { new RuntimeException("Transaction not found") }

    def party = partyRepository.findById(partyId)
            .orElseThrow { new RuntimeException("Party not found") }

    BigDecimal oldInitial = transaction.paymentHistory
            ?.find { it.remarks == "Initial payment" }
            ?.amount ?: 0.0

    BigDecimal oldAdvance = transaction.paymentHistory
            ?.find { it.paymentMode == "ADVANCE" }
            ?.amount ?: 0.0

    // Update basic fields
    transaction.quantity = transactionDetails.quantity
    transaction.rate = transactionDetails.rate
    transaction.type = transactionDetails.type
    transaction.invoiceNumber = transactionDetails.invoiceNumber
    transaction.vehicleNumber = transactionDetails.vehicleNumber
    transaction.remarks = transactionDetails.remarks

    transaction.calculateAmount()

    BigDecimal newInitial = initialAmount ?: oldInitial
    BigDecimal newAdvance = oldAdvance

    if (useAdvanceEdit != null) {
        if (useAdvanceEdit) {
            newAdvance = advanceAmountEdit ?: 0.0
        } else {
            newAdvance = 0.0
        }
    }

    BigDecimal additionalPayments =
            transaction.paymentHistory
                    ?.findAll { it.remarks != "Initial payment" && it.paymentMode != "ADVANCE" }
                    ?.sum { it.amount } ?: 0.0

    BigDecimal maxInitialAllowed =
            transaction.amount - additionalPayments + oldInitial

    if (newInitial > maxInitialAllowed) {
        throw new RuntimeException("Initial exceeds allowed limit")
    }

    BigDecimal maxAdvanceAllowed =
            transaction.amount - additionalPayments - newInitial + oldAdvance

    if (newAdvance > maxAdvanceAllowed) {
        throw new RuntimeException("Advance exceeds allowed limit")
    }

    // ----- Update Initial -----
    if (newInitial != oldInitial) {

        transaction.paymentHistory.removeIf { it.remarks == "Initial payment" }

        if (newInitial > 0) {
            createInitialPayment(transaction, newInitial)
        }
    }

    // ----- Update Advance -----
    if (newAdvance != oldAdvance) {

        if (oldAdvance > 0) {

            cashPaymentService.adjustAdvanceBalance(
                    party,
                    transaction.type,
                    oldAdvance,
                    true,
                    true
            )

            transaction.paymentHistory.removeIf { it.paymentMode == "ADVANCE" }
        }

        if (newAdvance > 0) {

            validateAndProcessAdvancePayment(
                    transaction,
                    party,
                    newAdvance
            )
        }
    }

    transaction.updatePaymentState()
    partyService.recalculatePartyBalance(party.id)

    return transactionRepository.save(transaction)
}

}
