package com.trading.app.service
import groovy.transform.PackageScope
import com.trading.app.exception.InvalidTransactionException
import com.trading.app.exception.ValidationException

import com.trading.app.entity.*
import com.trading.app.entity.account.*
import com.trading.app.entity.party.*
import com.trading.app.entity.ledger.*
import com.trading.app.dto.TransactionDTO
import com.trading.app.repository.*
import com.trading.app.util.InputValidator
import com.trading.app.service.BalanceCalculator
import com.trading.app.service.TransactionValidator
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.time.LocalDateTime

@Service
class TransactionService {

    // Key used on PaymentHistory.remarks to identify the tx's initial (create-time) payment.
    static final String INITIAL_PAYMENT_REMARK = "Initial payment"

    @PackageScope final TransactionRepository transactionRepository
    @PackageScope final PartyRepository partyRepository
    @PackageScope final ProductService productService
    @PackageScope final InventoryService inventoryService
    @PackageScope final AccountService accountService
    @PackageScope final InputValidator inputValidator
    @PackageScope final BalanceCalculator balanceCalculator
    @PackageScope final TransactionValidator transactionValidator
    @PackageScope final PaymentService paymentService
    @PackageScope final AdvanceService advanceService
    @PackageScope final FinancialYearService financialYearService
    @PackageScope final FirmSettingsService firmSettingsService

    TransactionService(TransactionRepository transactionRepository, PartyRepository partyRepository, ProductService productService, InventoryService inventoryService, AccountService accountService, InputValidator inputValidator, BalanceCalculator balanceCalculator, TransactionValidator transactionValidator, PaymentService paymentService, AdvanceService advanceService, FinancialYearService financialYearService, FirmSettingsService firmSettingsService) {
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
        this.financialYearService = financialYearService
        this.firmSettingsService = firmSettingsService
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

        // Auto-calculate financial year based on transaction date
        if (!transaction.financialYear) {
            transaction.financialYear = financialYearService.calculateFinancialYear(transaction.transactionDate.toLocalDate())
        }

        BigDecimal initialPayment = transaction.initialPayment ?: 0.0G

        inputValidator.validateAmount(initialPayment, true)

        if (initialPayment > 0) {
            if (initialPaymentAccountId == null)
                throw new ValidationException("Initial payment requires an account selection.")
            def acct = accountService.getById(initialPaymentAccountId)
            paymentService.addPaymentRecord(transaction, initialPayment, LocalDate.now(), "CASH", null, INITIAL_PAYMENT_REMARK, acct)
            transaction.initialPayment = 0.0G  // materialized into PaymentHistory; drop the carrier
        }

        def saved = transactionRepository.save(transaction)

        // Apply advance if provided at creation time
        if (advanceAmount && advanceAmount > 0) {
            advanceService.applyAdvanceToTransaction(saved, advanceAmount)
            transactionRepository.save(saved)  // Persist advance PaymentHistory that was added to the collection
        }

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
    // ─── FINANCIAL YEAR CLOSING ─────────────────────────────────────────────

    /**
     * Prevent editing of closed transactions.
     * Throw exception if attempting to modify a transaction locked by financial year closing.
     */
    private void validateNotClosed(Transaction transaction) {
        if (transaction.closedAt != null) {
            throw new InvalidTransactionException(
                "Cannot edit transaction ${transaction.invoiceNumber}: financial year ${transaction.financialYear} is closed. " +
                "Only adjustments are allowed."
            )
        }
    }

    // ─── UPDATE ──────────────────────────────────────────────────────────────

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
        validateNotClosed(transaction)  // Prevent editing closed FY transactions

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
        if (context.typeChanged) {
            throw new ValidationException("Transaction type cannot be changed after creation. Type is ${context.originalType}; cannot change to ${details.type}")
        }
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
        transaction.discountAmount = details.discountAmount ?: 0.0G
        transaction.type = details.type
        transaction.invoiceNumber = details.invoiceNumber
        transaction.vehicleNumber = details.vehicleNumber
        transaction.remarks = details.remarks
        if (context.productChanged) transaction.product = details.product
        transaction.calculateAmount()
    }

    private void reconcileInitialPayment(Transaction transaction, BigDecimal newInitialAmount, Long initialPaymentAccountId) {
        BigDecimal oldInitial = transaction.paymentHistory?.find { it.remarks == INITIAL_PAYMENT_REMARK }?.amount ?: 0.0
        BigDecimal finalInitial = newInitialAmount != null ? newInitialAmount : oldInitial
        BigDecimal otherPaymentsTotal = transaction.paymentHistory?.findAll { it.remarks != INITIAL_PAYMENT_REMARK }?.sum { it.amount } ?: 0.0
        BigDecimal maxInitialAllowed = transaction.amount - otherPaymentsTotal

        if (finalInitial > maxInitialAllowed)
            throw new ValidationException("Initial payment (₹${finalInitial}) exceeds remaining transaction amount (₹${maxInitialAllowed})")

        if (finalInitial != oldInitial) {
            def existingInitialAccount = transaction.paymentHistory?.find { it.remarks == INITIAL_PAYMENT_REMARK }?.account
            transaction.paymentHistory.removeIf { it.remarks == INITIAL_PAYMENT_REMARK }
            if (finalInitial > 0) {
                def acct = initialPaymentAccountId ? accountService.getById(initialPaymentAccountId) : existingInitialAccount
                if (acct == null) throw new ValidationException("Initial payment requires an account selection.")
                paymentService.addPaymentRecord(transaction, finalInitial, LocalDate.now(), "CASH", null, INITIAL_PAYMENT_REMARK, acct)
            }
        }
    }

    private void reconcileAdvancePayment(Transaction transaction, Map context, Party newParty, Boolean useAdvance, BigDecimal newAdvanceAmount) {
        // ponytail: advance no longer auto-applied via edit form. Any existing advance payment
        // rows on a legacy transaction must still be reversible (e.g. when party changes), so we
        // reverse but never re-apply from this path.
        BigDecimal oldAdvance = context.existingAdvance
        if (oldAdvance > 0 && (context.partyChanged || context.needsAdvanceRecalc)) {
            advanceService.reverseAdvanceOnTransaction(context.oldParty, context.originalType, oldAdvance)
            transaction.clearAdvancePayments()
        }

        if (context.partyChanged) transaction.party = newParty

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

    // ─── QUERIES ─────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    List<TransactionDTO> getAllTransactions() {
        def firm = firmSettingsService.getSettings()
        def firmTurnover = firm?.annualTurnover ?: 0.0G
        def transactions = transactionRepository.findAllByOrderByTransactionDateDesc()
        transactions.each { t ->
            t.paymentHistory?.size() // force-load lazy collection
            // Templates and edit-form controller read payment.account.id/.name; with OSIV
            // off, each PaymentHistory's LAZY @ManyToOne account must be touched here.
            t.paymentHistory?.each { p -> p.account?.name }
            t.updatePaymentState()
        }
        return transactions.collect { new TransactionDTO(it, it.paymentHistory?.size() ?: 0, firmTurnover) }
    }

    @Transactional(readOnly = true)
    Transaction findById(Long id) {
        transactionRepository.findById(id).orElse(null)
    }

    @Transactional(readOnly = true)
    TransactionDTO getById(Long id) {
        def firm = firmSettingsService.getSettings()
        def firmTurnover = firm?.annualTurnover ?: 0.0G
        def t = transactionRepository.findById(id)
            .orElseThrow { new InvalidTransactionException("Transaction not found: $id") }
        t.paymentHistory?.size()
        // Same lazy-account force-load as getAllTransactions — the edit controller
        // reads initialPayment.account.id outside the tx boundary.
        t.paymentHistory?.each { p -> p.account?.name }
        t.updatePaymentState()
        return new TransactionDTO(t, t.paymentHistory?.size() ?: 0, firmTurnover)
    }

    @Transactional(readOnly = true)
    List<TransactionDTO> findByDateRange(LocalDate fromDate, LocalDate toDate) {
        def firm = firmSettingsService.getSettings()
        def firmTurnover = firm?.annualTurnover ?: 0.0G
        LocalDateTime startOfDay = fromDate.atStartOfDay()
        LocalDateTime endOfDay = toDate.plusDays(1).atStartOfDay()

        def transactions = transactionRepository.findByTransactionDateBetweenWithPayments(startOfDay, endOfDay)
        transactions.each { t ->
            t.updatePaymentState()
        }
        return transactions.collect { new TransactionDTO(it, it.paymentHistory?.size() ?: 0, firmTurnover) }
    }

    // ─── PRIVATE HELPERS ─────────────────────────────────────────────────────

    private void validateStock(Transaction transaction, Long editingTransactionId) {
        if (transaction.type != TransactionType.SALE) return

        BigDecimal allowed = editingTransactionId == null
            ? inventoryService.availableForNewSale(transaction.product)
            : inventoryService.availableForEditSale(transaction.product, editingTransactionId)

        transactionValidator.validateStock(transaction.product, allowed, transaction.quantity)
    }
    Long countTransactionsForUser() {
        return transactionRepository.count() ?: 0L
    }
}
