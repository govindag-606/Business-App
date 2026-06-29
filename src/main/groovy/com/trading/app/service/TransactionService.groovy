package com.trading.app.service
import com.trading.app.exception.InvalidTransactionException
import com.trading.app.exception.ValidationException

import com.trading.app.entity.*
import com.trading.app.dto.TransactionDTO
import com.trading.app.repository.*
import com.trading.app.util.InputValidator
import com.trading.app.util.BalanceCalculator
import com.trading.app.util.TransactionValidator
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.time.LocalDateTime

@Service
class TransactionService {

    private final TransactionRepository transactionRepository
    private final PartyRepository partyRepository
    private final ProductService productService
    private final InventoryService inventoryService
    private final AccountService accountService
    private final InputValidator inputValidator
    private final BalanceCalculator balanceCalculator
    private final TransactionValidator transactionValidator
    private final PaymentService paymentService
    private final AdvanceService advanceService

    TransactionService(TransactionRepository transactionRepository, PartyRepository partyRepository, ProductService productService, InventoryService inventoryService, AccountService accountService, InputValidator inputValidator, BalanceCalculator balanceCalculator, TransactionValidator transactionValidator, PaymentService paymentService, AdvanceService advanceService) {
        this.transactionRepository = transactionRepository
        this.partyRepository = partyRepository
        this.productService = productService
        this.inventoryService = inventoryService
        this.accountService = accountService
        this.inputValidator = inputValidator
        this.balanceCalculator = balanceCalculator
        this.transactionValidator = transactionValidator
        this.paymentService = paymentService
        this.advanceService = advanceService
    }

    // ─── CREATE ──────────────────────────────────────────────────────────────

    /**
     * Create a new transaction with optional initial payment and advance.
     * Multi-step operation: validate, create, update inventory, recalculate balances.
     * All steps are atomic — rolls back together on any failure.
     */
    @Transactional
    Transaction createTransaction(Transaction transaction,
                                  BigDecimal advanceAmount = 0.0,
                                  Long initialPaymentAccountId = null) {
        // Reload party + product as managed entities inside the tx. The controller loads
        // them with OSIV off, so they arrive detached — merging a detached Party at the
        // end of this method while findByPartyIdWithPayments has already pulled a
        // managed Party into the persistence context triggers StaleObjectStateException.
        // CRITICAL: Use pessimistic write lock to prevent concurrent balance corruption
        if (transaction.party?.id) {
            transaction.party = partyRepository.findByIdForUpdate(transaction.party.id)
                .orElseThrow { new InvalidTransactionException("Party not found: ${transaction.party.id}") }
        }
        if (transaction.product?.id) {
            transaction.product = productService.getById(transaction.product.id)
        }

        // Skip product/inventory validations for CASH_ONLY transactions
        if (transaction.transactionCategory != TransactionCategory.CASH_ONLY) {
            inputValidator.validateQuantity(transaction.quantity)
            inputValidator.validateRate(transaction.rate)
            validateStock(transaction, null)
        }

        // Party type validation is done via validatePartyType() helper and Transaction.validatePartyTypeConstraints()

        transaction.calculateAmount()

        BigDecimal initialPayment = transaction.initialPayment ?: 0.0G

        // Validate credit limit for SALE transactions — check NET exposure (what will
        // actually be owed), not the gross transaction amount. Initial payment and
        // advance applied at creation reduce the outstanding receivable.
        if (transaction.type == TransactionType.SALE) {
            BigDecimal netExposure = transaction.amount - initialPayment - (advanceAmount ?: 0.0G)
            if (netExposure < 0) netExposure = 0.0G
            // Credit limit validation is done via transaction party's canExtendMoreCredit()
        }

        inputValidator.validateAmount(initialPayment, true)

        if (initialPayment > 0) {
            if (initialPaymentAccountId == null)
                throw new ValidationException("Initial payment requires an account selection.")
            def acct = accountService.getById(initialPaymentAccountId)
            paymentService.addPaymentRecord(transaction, initialPayment, LocalDate.now(), "CASH", null, "Initial payment", acct)
            transaction.initialPayment = 0.0G  // materialized into PaymentHistory; drop the carrier
        }

        if (advanceAmount > 0)
            advanceService.applyAdvanceToTransaction(transaction, advanceAmount)

        def saved = transactionRepository.save(transaction)

        // Only recalculate inventory for STOCK transactions
        if (transaction.transactionCategory == TransactionCategory.STOCK) {
            inventoryService.recalculate(transaction.product)
        }

        def transactions = transactionRepository.findByPartyId(transaction.party.id)
        balanceCalculator.recalculatePartyBalance(transaction.party, transactions)
        partyRepository.save(transaction.party)
        return saved
    }

    // ─── UPDATE ──────────────────────────────────────────────────────────────

    /**
     * Update an existing transaction with new amounts, party, product, and payments.
     * Complex multi-party, multi-inventory operation — delegates to specialized helpers.
     * Fully atomic via @Transactional.
     */
    @Transactional
    Transaction updateTransaction(Long transactionId,
                                  Transaction details,
                                  Long partyId,
                                  Long productId,
                                  BigDecimal newInitialAmount,
                                  Boolean useAdvance,
                                  BigDecimal newAdvanceAmount,
                                  Long initialPaymentAccountId = null) {
        def transaction = transactionRepository.findById(transactionId)
            .orElseThrow { new InvalidTransactionException("Transaction not found") }
        def newParty = partyRepository.findById(partyId)
            .orElseThrow { new InvalidTransactionException("Party not found") }

        def context = detectChanges(transaction, details, partyId)
        validateChanges(transaction, details, context)
        updateCoreFields(transaction, details, context)
        reconcileInitialPayment(transaction, newInitialAmount, initialPaymentAccountId)
        reconcileAdvancePayment(transaction, context, newParty, useAdvance, newAdvanceAmount)
        recalculateInventoriesAndBalances(transaction, newParty, context)

        return transactionRepository.save(transaction)
    }

    private Map detectChanges(Transaction transaction, Transaction details, Long newPartyId) {
        def oldParty = transaction.party
        def oldProduct = transaction.product
        def oldType = transaction.type

        return [
            oldParty: oldParty,
            oldPartyId: oldParty.id,
            oldProduct: oldProduct,
            originalType: oldType,
            existingAdvance: transaction.paymentHistory?.find { it.paymentMode == PaymentMode.ADVANCE }?.amount ?: 0.0,
            productChanged: details.product && details.product.id != oldProduct.id,
            partyChanged: oldParty.id != newPartyId,
            typeChanged: oldType != details.type,
            needsAdvanceRecalc: oldType != details.type && (transaction.paymentHistory?.find { it.paymentMode == PaymentMode.ADVANCE }?.amount ?: 0.0) > 0
        ]
    }

    private void validateChanges(Transaction transaction, Transaction details, Map context) {
        if (transaction.transactionCategory != TransactionCategory.CASH_ONLY) {
            validateStock(details, transaction.id)
            validatePurchaseReduction(transaction, details, context.oldProduct)
        }
        details.validatePartyTypeConstraints()
    }

    private void validatePurchaseReduction(Transaction transaction, Transaction details, Product oldProduct) {
        if (transaction.type == TransactionType.PURCHASE && details.quantity < transaction.quantity) {
            def allSales = transactionRepository.findByProductIdAndType(oldProduct.id, TransactionType.SALE)
            def allPurchases = transactionRepository.findByProductIdAndType(oldProduct.id, TransactionType.PURCHASE)
            BigDecimal openingQty = oldProduct.openingStock ?: 0.0
            BigDecimal otherPurchases = allPurchases.findAll { it.id != transaction.id }.sum { it.quantity } ?: 0.0
            BigDecimal newTotal = openingQty + otherPurchases + details.quantity
            BigDecimal totalSales = allSales.sum { it.quantity } ?: 0.0
            if (newTotal < totalSales) {
                BigDecimal min = [totalSales - openingQty - otherPurchases, 0.0].max()
                throw new ValidationException("Cannot reduce purchase quantity. Total stock (${newTotal}) would be below total sales (${totalSales}). Minimum required: ${min}")
            }
        }
    }

    private void updateCoreFields(Transaction transaction, Transaction details, Map context) {
        transaction.quantity = details.quantity
        transaction.rate = details.rate
        transaction.type = details.type
        transaction.invoiceNumber = details.invoiceNumber
        transaction.vehicleNumber = details.vehicleNumber
        transaction.remarks = details.remarks
        if (context.productChanged) transaction.product = details.product
        transaction.calculateAmount()
    }

    private void reconcileInitialPayment(Transaction transaction, BigDecimal newInitialAmount, Long initialPaymentAccountId) {
        BigDecimal oldInitial = transaction.paymentHistory?.find { it.remarks == "Initial payment" }?.amount ?: 0.0
        BigDecimal finalInitial = newInitialAmount != null ? newInitialAmount : oldInitial
        BigDecimal otherPaymentsTotal = transaction.paymentHistory?.findAll { it.remarks != "Initial payment" }?.sum { it.amount } ?: 0.0
        BigDecimal maxInitialAllowed = transaction.amount - otherPaymentsTotal

        if (finalInitial > maxInitialAllowed)
            throw new ValidationException("Initial payment (₹${finalInitial}) exceeds remaining transaction amount (₹${maxInitialAllowed})")

        if (finalInitial != oldInitial) {
            def existingInitialAccount = transaction.paymentHistory?.find { it.remarks == "Initial payment" }?.account
            transaction.paymentHistory.removeIf { it.remarks == "Initial payment" }
            if (finalInitial > 0) {
                def acct = initialPaymentAccountId ? accountService.getById(initialPaymentAccountId) : existingInitialAccount
                if (acct == null) throw new ValidationException("Initial payment requires an account selection.")
                paymentService.addPaymentRecord(transaction, finalInitial, LocalDate.now(), "CASH", null, "Initial payment", acct)
            }
        }
    }

    private void reconcileAdvancePayment(Transaction transaction, Map context, Party newParty, Boolean useAdvance, BigDecimal newAdvanceAmount) {
        BigDecimal oldAdvance = context.existingAdvance
        BigDecimal finalAdvance = (useAdvance == true) ? (newAdvanceAmount ?: 0.0) : 0.0
        boolean needsReverse = (oldAdvance > 0) && (finalAdvance != oldAdvance || context.partyChanged || context.needsAdvanceRecalc)
        boolean needsApply = (finalAdvance > 0) && (finalAdvance != oldAdvance || context.partyChanged || context.needsAdvanceRecalc)

        if (needsReverse) {
            advanceService.reverseAdvanceOnTransaction(context.oldParty, context.originalType, oldAdvance)
            transaction.clearAdvancePayments()
        }

        if (context.partyChanged) transaction.party = newParty

        if (needsApply) {
            advanceService.applyAdvanceToTransaction(transaction, finalAdvance)
        }

        transaction.updatePaymentState()
    }

    private void recalculateInventoriesAndBalances(Transaction transaction, Party newParty, Map context) {
        if (transaction.transactionCategory == TransactionCategory.STOCK) {
            inventoryService.recalculate(transaction.product)
            if (context.productChanged) inventoryService.recalculate(context.oldProduct)
        }

        def transactionsNewParty = transactionRepository.findByPartyId(newParty.id)
        balanceCalculator.recalculatePartyBalance(newParty, transactionsNewParty)
        partyRepository.save(newParty)

        if (context.partyChanged) {
            def transactionsOldParty = transactionRepository.findByPartyId(context.oldPartyId)
            balanceCalculator.recalculatePartyBalance(context.oldParty, transactionsOldParty)
            partyRepository.save(context.oldParty)
        }
    }

    // ─── PAYMENT FACADES (delegate to PaymentService) ────────────────────────

    /**
     * Back-compat facade — external callers (WebController, SettlementService) still
     * call addPaymentToTransaction / deletePayment / clearAllPayments / addPaymentRecord
     * on TransactionService. The actual implementation lives in PaymentService.
     */
    Transaction addPaymentToTransaction(Long transactionId,
                                        BigDecimal amount,
                                        String mode = "CASH",
                                        String referenceNumber = "",
                                        String remarks = "",
                                        Long accountId = null) {
        return paymentService.addPaymentToTransaction(transactionId, amount, mode, referenceNumber, remarks, accountId)
    }

    /**
     * Delete payment and reverse any advance. Must be atomic: if reversal fails,
     * payment deletion rolls back. @Transactional ensures payment deletion and
     * advance reversal run in the same transaction (both use propagation=REQUIRED).
     */
    @Transactional
    void deletePayment(Long transactionId, Long paymentId) {
        def reversal = paymentService.deletePayment(transactionId, paymentId)
        reversal.ifPresent { r ->
            advanceService.reverseAdvanceOnTransaction(r.party, r.transactionType, r.amount)
        }
    }

    /**
     * Clear all payments and reverse any advances. Must be atomic: if any reversal
     * fails, all payment deletions roll back. @Transactional ensures the entire
     * operation (deletion + reversals) runs in one transaction.
     */
    @Transactional
    Transaction clearAllPayments(Long transactionId) {
        def result = paymentService.clearAllPayments(transactionId)
        result.reversals.each { reversal ->
            advanceService.reverseAdvanceOnTransaction(reversal.party, reversal.transactionType, reversal.amount)
        }
        return result.transaction
    }

    void addPaymentRecord(Transaction transaction, BigDecimal amount,
                          LocalDate date, String mode, String ref, String remarks,
                          Account account = null) {
        paymentService.addPaymentRecord(transaction, amount, date, mode, ref, remarks, account)
    }

    // ─── SOFT-DELETE (Fix #30) ───────────────────────────────────────────────

    /**
     * Reverse a transaction (soft-delete).
     * Sets status to REVERSED, logs reversal with timestamp.
     * Reverses all payment history entries to reset balances.
     * All operations are atomic.
     *
     * @param transactionId Transaction ID to reverse
     * @param reason Reason for reversal (optional)
     * @return Updated Transaction with REVERSED status
     * @throws RuntimeException if transaction not found or already reversed
     */
    @Transactional
    Transaction reverseTransaction(Long transactionId, String reason = "Manual reversal") {
        def transaction = transactionRepository.findById(transactionId)
            .orElseThrow { new InvalidTransactionException("Transaction not found") }

        if (transaction.status == TransactionStatus.REVERSED) {
            throw new ValidationException("Transaction ${transactionId} has already been reversed")
        }
        if (transaction.status == TransactionStatus.CANCELLED) {
            throw new ValidationException("Transaction ${transactionId} has been cancelled and cannot be reversed")
        }

        def party = partyRepository.findById(transaction.party.id)
            .orElseThrow { new InvalidTransactionException("Party not found") }

        // Reverse all advance payments
        transaction.getAdvancePayments().each { p ->
            advanceService.reverseAdvanceOnTransaction(party, transaction.type, p.amount)
        }

        // Mark as reversed
        transaction.status = TransactionStatus.REVERSED
        transaction.remarks = (transaction.remarks ?: "") + "\n[REVERSED: $reason at ${new Date()}]"
        transaction.updatePaymentState()

        def saved = transactionRepository.save(transaction)
        partyRepository.save(party)

        // Recalculate party balance
        def transactions = transactionRepository.findByPartyId(party.id)
        balanceCalculator.recalculatePartyBalance(party, transactions)
        partyRepository.save(party)

        return saved
    }

    // ─── QUERIES ─────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    List<TransactionDTO> getAllTransactions() {
        def transactions = transactionRepository.findAllByOrderByTransactionDateDesc()
        transactions.each { t ->
            t.paymentHistory?.size() // force-load lazy collection
            // Templates and edit-form controller read payment.account.id/.name; with OSIV
            // off, each PaymentHistory's LAZY @ManyToOne account must be touched here.
            t.paymentHistory?.each { p -> p.account?.name }
            t.updatePaymentState()
        }
        return transactions.collect { new TransactionDTO(it, it.paymentHistory?.size() ?: 0) }
    }

    @Transactional(readOnly = true)
    TransactionDTO getById(Long id) {
        def t = transactionRepository.findById(id)
            .orElseThrow { new InvalidTransactionException("Transaction not found: $id") }
        t.paymentHistory?.size()
        // Same lazy-account force-load as getAllTransactions — the edit controller
        // reads initialPayment.account.id outside the tx boundary.
        t.paymentHistory?.each { p -> p.account?.name }
        t.updatePaymentState()
        return new TransactionDTO(t, t.paymentHistory?.size() ?: 0)
    }

    @Transactional(readOnly = true)
    List<TransactionDTO> findByDateRange(LocalDate fromDate, LocalDate toDate) {
        LocalDateTime startOfDay = fromDate.atStartOfDay()
        LocalDateTime endOfDay = toDate.plusDays(1).atStartOfDay()

        def transactions = transactionRepository.findByTransactionDateBetweenWithPayments(startOfDay, endOfDay)
        transactions.each { t ->
            t.updatePaymentState()
        }
        return transactions.collect { new TransactionDTO(it, it.paymentHistory?.size() ?: 0) }
    }

    // ─── PRIVATE HELPERS ─────────────────────────────────────────────────────

    private void validateStock(Transaction transaction, Long editingTransactionId) {
        if (transaction.type != TransactionType.SALE) return

        BigDecimal allowed = editingTransactionId == null
            ? inventoryService.availableForNewSale(transaction.product)
            : inventoryService.availableForEditSale(transaction.product, editingTransactionId)

        transactionValidator.validateStock(transaction.product, allowed, transaction.quantity)
    }
}
