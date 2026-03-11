package com.trading.app.service

import com.trading.app.entity.*
import com.trading.app.repository.*
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate

@Service
@Transactional
class TransactionService {

    @Autowired TransactionRepository    transactionRepository
    @Autowired PartyRepository          partyRepository
    @Autowired PaymentHistoryRepository paymentHistoryRepository
    @Autowired CashPaymentService       cashPaymentService
    @Autowired PartyService             partyService
    @Autowired InventoryService         inventoryService

    // ─── CREATE ──────────────────────────────────────────────────────────────

    Transaction createTransaction(Transaction transaction, BigDecimal advanceAmount = 0.0) {
        if (!transaction.quantity || transaction.quantity <= 0)
            throw new RuntimeException("Quantity must be greater than 0")
        if (!transaction.rate || transaction.rate <= 0)
            throw new RuntimeException("Rate must be greater than 0")

        validateStock(transaction, null)

        transaction.calculateAmount()

        if ((transaction.paidAmount ?: 0.0) > transaction.amount)
            throw new RuntimeException("Initial payment (₹${transaction.paidAmount}) cannot exceed transaction amount (₹${transaction.amount})")

        if ((transaction.paidAmount ?: 0.0) > 0)
            addPaymentRecord(transaction, transaction.paidAmount, LocalDate.now(), "CASH", null, "Initial payment")

        if (advanceAmount > 0)
            applyAdvanceToTransaction(transaction, advanceAmount)

        transaction.updatePaymentState()

        def saved = transactionRepository.save(transaction)
        inventoryService.recalculate(transaction.product)
        partyService.recalculatePartyBalance(transaction.party.id)
        return saved
    }

    // ─── UPDATE ──────────────────────────────────────────────────────────────

    Transaction updateTransaction(Long transactionId,
                                  Transaction details,
                                  Long partyId,
                                  Long productId,
                                  BigDecimal newInitialAmount,
                                  Boolean useAdvance,
                                  BigDecimal newAdvanceAmount) {

        def transaction = transactionRepository.findById(transactionId)
            .orElseThrow { new RuntimeException("Transaction not found") }
        def party = partyRepository.findById(partyId)
            .orElseThrow { new RuntimeException("Party not found") }
        // product is resolved by the controller and stored on details before calling this method

        Product oldProduct  = transaction.product
        Long    oldPartyId  = transaction.party.id
        String  originalType = transaction.type  // capture before any field updates
        boolean productChanged = details.product && details.product.id != oldProduct.id
        boolean partyChanged   = (oldPartyId != partyId)

        // Stock validation
        validateStock(details, transactionId)

        // Purchase-reduction guard: total stock must stay >= total sales
        if (transaction.type == "PURCHASE" && details.quantity < transaction.quantity) {
            def allSales   = transactionRepository.findByProductIdAndType(oldProduct.id, "SALE")
            def allPurchases = transactionRepository.findByProductIdAndType(oldProduct.id, "PURCHASE")
            BigDecimal openingQty     = oldProduct.openingStock ?: 0.0
            BigDecimal otherPurchases = allPurchases.findAll { it.id != transactionId }.sum { it.quantity } ?: 0.0
            BigDecimal newTotal       = openingQty + otherPurchases + details.quantity
            BigDecimal totalSales     = allSales.sum { it.quantity } ?: 0.0
            if (newTotal < totalSales) {
                BigDecimal min = [totalSales - openingQty - otherPurchases, 0.0].max()
                throw new RuntimeException(
                    "Cannot reduce purchase quantity. Total stock (${newTotal}) would be below total sales (${totalSales}). Minimum required: ${min}"
                )
            }
        }

        // Update core fields
        transaction.quantity      = details.quantity
        transaction.rate          = details.rate
        transaction.type          = details.type
        transaction.invoiceNumber = details.invoiceNumber
        transaction.vehicleNumber = details.vehicleNumber
        transaction.remarks       = details.remarks
        if (productChanged) transaction.product = details.product
        transaction.calculateAmount()

        // Reconcile initial payment
        BigDecimal oldInitial  = transaction.paymentHistory?.find { it.remarks == "Initial payment" }?.amount ?: 0.0
        BigDecimal finalInitial = newInitialAmount != null ? newInitialAmount : oldInitial
        if (finalInitial > transaction.amount)
            throw new RuntimeException("Initial payment (₹${finalInitial}) cannot exceed transaction amount (₹${transaction.amount})")
        if (finalInitial != oldInitial) {
            transaction.paymentHistory.removeIf { it.remarks == "Initial payment" }
            if (finalInitial > 0)
                addPaymentRecord(transaction, finalInitial, transaction.transactionDate, "CASH", null, "Initial payment")
        }

        // Reconcile advance payment
        BigDecimal oldAdvance  = transaction.paymentHistory?.find { it.paymentMode == "ADVANCE" }?.amount ?: 0.0
        BigDecimal finalAdvance = (useAdvance == true) ? (newAdvanceAmount ?: 0.0) : 0.0

        if (finalAdvance != oldAdvance) {
            // Reverse old advance — use originalType (transaction.type may have changed above)
            if (oldAdvance > 0) {
                cashPaymentService.adjustAdvanceBalance(party, originalType, oldAdvance, true, true)
                partyRepository.save(party)
                transaction.paymentHistory.removeIf { it.paymentMode == "ADVANCE" }
            }
            // Apply new advance
            if (finalAdvance > 0)
                applyAdvanceToTransaction(transaction, finalAdvance)
        }

        transaction.updatePaymentState()
        def saved = transactionRepository.save(transaction)

        inventoryService.recalculate(saved.product)
        if (productChanged) inventoryService.recalculate(oldProduct)
        partyService.recalculatePartyBalance(partyId)
        if (partyChanged) partyService.recalculatePartyBalance(oldPartyId)
        return saved
    }

    // ─── PAYMENTS ────────────────────────────────────────────────────────────

    Transaction addPaymentToTransaction(Long transactionId,
                                        BigDecimal amount,
                                        String mode = "CASH",
                                        String referenceNumber = "",
                                        String remarks = "") {
        def transaction = transactionRepository.findById(transactionId)
            .orElseThrow { new RuntimeException("Transaction not found") }

        if (!amount || amount <= 0)
            throw new RuntimeException("Payment amount must be greater than 0")
        if (amount > transaction.dueAmount)
            throw new RuntimeException("Payment amount (${amount}) exceeds due amount (${transaction.dueAmount})")
        if (mode == "ADVANCE" && transaction.paymentHistory?.any { it.paymentMode == "ADVANCE" })
            throw new RuntimeException("This transaction already has an advance payment")

        def payment = new PaymentHistory(
            transaction    : transaction,
            amount         : amount,
            paymentDate    : LocalDate.now(),
            paymentMode    : mode,
            referenceNumber: referenceNumber,
            remarks        : remarks ?: "Additional payment"
        )
        paymentHistoryRepository.save(payment)
        transaction.paymentHistory.add(payment)

        if (mode == "ADVANCE") {
            cashPaymentService.adjustAdvanceBalance(transaction.party, transaction.type, amount, true)
            partyRepository.save(transaction.party)
        }

        transaction.updatePaymentState()
        partyService.recalculatePartyBalance(transaction.party.id)
        return transactionRepository.save(transaction)
    }

    void deletePayment(Long transactionId, Long paymentId) {
        // Load all three entities explicitly — avoids lazy-collection and proxy issues
        def transaction = transactionRepository.findById(transactionId)
            .orElseThrow { new RuntimeException("Transaction not found") }
        def payment = paymentHistoryRepository.findById(paymentId)
            .orElseThrow { new RuntimeException("Payment not found") }
        def party = partyRepository.findById(transaction.party.id)
            .orElseThrow { new RuntimeException("Party not found") }

        if (payment.paymentMode == "ADVANCE") {
            cashPaymentService.adjustAdvanceBalance(party, transaction.type, payment.amount, true, true)
            partyRepository.save(party)
        }

        // Explicit delete first, then remove from collection so orphanRemoval is consistent
        paymentHistoryRepository.deleteById(paymentId)
        paymentHistoryRepository.flush()
        transaction.paymentHistory.removeIf { it.id == paymentId }
        transaction.updatePaymentState()
        transactionRepository.save(transaction)
        partyService.recalculatePartyBalance(party.id)
    }

    Transaction clearAllPayments(Long transactionId) {
        def transaction = transactionRepository.findById(transactionId)
            .orElseThrow { new RuntimeException("Transaction not found") }
        def party = partyRepository.findById(transaction.party.id)
            .orElseThrow { new RuntimeException("Party not found") }

        // Force-load payment history, then reverse any advance payments
        def payments = paymentHistoryRepository.findByTransactionId(transactionId)
        payments.findAll { it.paymentMode == "ADVANCE" }.each { p ->
            cashPaymentService.adjustAdvanceBalance(party, transaction.type, p.amount, true, true)
        }
        if (payments.any { it.paymentMode == "ADVANCE" }) {
            partyRepository.save(party)
        }

        paymentHistoryRepository.deleteAll(payments)
        paymentHistoryRepository.flush()
        transaction.paymentHistory.clear()
        transaction.updatePaymentState()  // recalculates paidAmount=0, dueAmount=amount from empty history

        def saved = transactionRepository.save(transaction)
        partyService.recalculatePartyBalance(party.id)
        return saved
    }

    // ─── QUERIES ─────────────────────────────────────────────────────────────

    List<Transaction> getAllTransactions() {
        def transactions = transactionRepository.findAllByOrderByTransactionDateDesc()
        transactions.each { t ->
            t.paymentHistory?.size() // force-load lazy collection
            t.updatePaymentState()
        }
        return transactions
    }

    Transaction getById(Long id) {
        def t = transactionRepository.findById(id)
            .orElseThrow { new RuntimeException("Transaction not found: $id") }
        t.paymentHistory?.size()
        t.updatePaymentState()
        return t
    }

    // ─── PRIVATE HELPERS ─────────────────────────────────────────────────────

    private void validateStock(Transaction transaction, Long editingTransactionId) {
        if (transaction.type != "SALE") return

        BigDecimal allowed = editingTransactionId == null
            ? inventoryService.availableForNewSale(transaction.product)
            : inventoryService.availableForEditSale(transaction.product, editingTransactionId)

        if (transaction.quantity > allowed) {
            throw new RuntimeException(
                "Insufficient stock! Available: ${allowed} ${transaction.product.unit}, Requested: ${transaction.quantity} ${transaction.product.unit}"
            )
        }
    }

    private void addPaymentRecord(Transaction transaction, BigDecimal amount,
                                   LocalDate date, String mode, String ref, String remarks) {
        transaction.paymentHistory.add(new PaymentHistory(
            transaction    : transaction,
            amount         : amount,
            paymentDate    : date,
            paymentMode    : mode,
            referenceNumber: ref,
            remarks        : remarks
        ))
    }

    private void applyAdvanceToTransaction(Transaction transaction, BigDecimal advanceAmount) {
        def party = transaction.party
        BigDecimal advanceBalance = party.advanceBalance ?: 0.0

        BigDecimal usable = 0.0
        if (transaction.type == "SALE"     && advanceBalance > 0) usable = advanceBalance
        if (transaction.type == "PURCHASE" && advanceBalance < 0) usable = advanceBalance.abs()

        BigDecimal alreadyPaid = transaction.paymentHistory
            .findAll { it.paymentMode != "ADVANCE" }.sum { it.amount } ?: 0.0
        BigDecimal remaining = transaction.amount - alreadyPaid
        BigDecimal maxAdvance = [usable, remaining].min()

        if (advanceAmount > maxAdvance)
            throw new RuntimeException("Advance amount cannot exceed available advance or remaining due. Maximum: ₹${maxAdvance}")

        cashPaymentService.adjustAdvanceBalance(party, transaction.type, advanceAmount, true)
        partyRepository.save(party)

        addPaymentRecord(transaction, advanceAmount, transaction.transactionDate,
                         "ADVANCE", null, "Paid from advance balance")
    }
}
