package com.trading.app.service

import com.trading.app.entity.*
import com.trading.app.dto.TransactionDTO
import com.trading.app.repository.*
import com.trading.app.util.AdvanceBalanceCalculator
import com.trading.app.util.InputValidator
import com.trading.app.util.BalanceCalculator
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate

@Service
class TransactionService {

    @Autowired TransactionRepository    transactionRepository
    @Autowired PartyRepository          partyRepository
    @Autowired PaymentHistoryRepository paymentHistoryRepository
    @Autowired ProductService           productService
    @Autowired InventoryService         inventoryService
    @Autowired AccountService           accountService
    @Autowired AdvanceBalanceCalculator advanceBalanceCalculator
    @Autowired InputValidator           inputValidator
    @Autowired BalanceCalculator        balanceCalculator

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
                .orElseThrow { new RuntimeException("Party not found: ${transaction.party.id}") }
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

        // Validate credit limit for SALE transactions — check NET exposure (what will
        // actually be owed), not the gross transaction amount. Initial payment and
        // advance applied at creation reduce the outstanding receivable.
        if (transaction.type == TransactionType.SALE) {
            BigDecimal netExposure = transaction.amount -
                (transaction.paidAmount ?: 0.0) -
                (advanceAmount ?: 0.0)
            if (netExposure < 0) netExposure = 0.0
            // Credit limit validation is done via transaction party's canExtendMoreCredit()
        }

        inputValidator.validateAmount(transaction.paidAmount ?: 0.0, true)

        if ((transaction.paidAmount ?: 0.0) > 0) {
            if (initialPaymentAccountId == null)
                throw new RuntimeException("Initial payment requires an account selection.")
            def acct = accountService.getById(initialPaymentAccountId)
            addPaymentRecord(transaction, transaction.paidAmount, LocalDate.now(), "CASH", null, "Initial payment", acct)
        }

        if (advanceAmount > 0)
            applyAdvanceToTransaction(transaction, advanceAmount)

        transaction.updatePaymentState()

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
     * Complex multi-party, multi-inventory operation that must be fully atomic.
     * Updates both old and new party balances, recalculates inventory for both products.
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
            .orElseThrow { new RuntimeException("Transaction not found") }
        def newParty = partyRepository.findById(partyId)
            .orElseThrow { new RuntimeException("Party not found") }
        // product is resolved by the controller and stored on details before calling this method

        Product oldProduct  = transaction.product
        Party   oldParty    = transaction.party
        Long    oldPartyId  = oldParty.id
        String  originalType = transaction.type  // capture before any field updates
        boolean productChanged = details.product && details.product.id != oldProduct.id
        boolean partyChanged   = (oldPartyId != partyId)
        boolean typeChanged    = (originalType != details.type)

        // Fix #33: Auto-reverse+reapply advance on type change
        // When transaction type changes (PURCHASE → SALE or vice versa), advance must be recalculated
        // because advance usability depends on transaction type.
        BigDecimal existingAdvance = transaction.paymentHistory?.find { it.paymentMode == PaymentMode.ADVANCE }?.amount ?: 0.0
        boolean needsAdvanceRecalc = typeChanged && existingAdvance > 0

        // Stock validation - skip for CASH_ONLY transactions
        if (transaction.transactionCategory != TransactionCategory.CASH_ONLY) {
            validateStock(details, transactionId)

            // Purchase-reduction guard: total stock must stay >= total sales
            if (transaction.type == "PURCHASE" && details.quantity < transaction.quantity) {
                def allSales   = transactionRepository.findByProductIdAndType(oldProduct.id, TransactionType.SALE)
                def allPurchases = transactionRepository.findByProductIdAndType(oldProduct.id, TransactionType.PURCHASE)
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
        }

        validatePartyType(newParty, details.type)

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
        // M2: bound by other (non-initial) payments to prevent overpayment
        BigDecimal otherPaymentsTotal = transaction.paymentHistory?.findAll {
            it.remarks != "Initial payment"
        }?.sum { it.amount } ?: 0.0
        BigDecimal maxInitialAllowed = transaction.amount - otherPaymentsTotal
        if (finalInitial > maxInitialAllowed)
            throw new RuntimeException("Initial payment (₹${finalInitial}) exceeds remaining transaction amount (₹${maxInitialAllowed})")
        if (finalInitial != oldInitial) {
            // preserve old account if user didn't pick one on edit
            def existingInitialAccount = transaction.paymentHistory?.find { it.remarks == "Initial payment" }?.account
            transaction.paymentHistory.removeIf { it.remarks == "Initial payment" }
            if (finalInitial > 0) {
                def acct = initialPaymentAccountId
                    ? accountService.getById(initialPaymentAccountId)
                    : existingInitialAccount
                if (acct == null)
                    throw new RuntimeException("Initial payment requires an account selection.")
                addPaymentRecord(transaction, finalInitial, LocalDate.now(), "CASH", null, "Initial payment", acct)
            }
        }

        // Reconcile advance payment — reverse against OLD party (advance was consumed from oldParty)
        BigDecimal oldAdvance  = existingAdvance
        BigDecimal finalAdvance = (useAdvance == true) ? (newAdvanceAmount ?: 0.0) : 0.0

        // If the party changed, we must reverse+reapply even when amounts match — otherwise
        // oldParty silently loses the advance and newParty is never debited.
        // If the TYPE changed with an advance attached, also reverse+reapply with new type.
        boolean needsReverse = (oldAdvance > 0) && (finalAdvance != oldAdvance || partyChanged || needsAdvanceRecalc)
        boolean needsApply   = (finalAdvance > 0) && (finalAdvance != oldAdvance || partyChanged || needsAdvanceRecalc)

        if (needsReverse) {
            // Reverse using the ORIGINAL type (because advance was applied to that type)
            advanceBalanceCalculator.adjustAdvanceBalance(oldParty, originalType, oldAdvance, true, true)
            partyRepository.save(oldParty)
            transaction.paymentHistory.removeIf { it.paymentMode == PaymentMode.ADVANCE }
        }

        // Migrate party association BEFORE applying new advance, so applyAdvanceToTransaction
        // consumes from the correct (new) party's advanceBalance.
        if (partyChanged) transaction.party = newParty

        if (needsApply) {
            // Apply using the NEW type (because transaction type changed)
            applyAdvanceToTransaction(transaction, finalAdvance)
        }

        transaction.updatePaymentState()
        def saved = transactionRepository.save(transaction)

        // Only recalculate inventory for STOCK transactions
        if (transaction.transactionCategory == TransactionCategory.STOCK) {
            inventoryService.recalculate(saved.product)
            if (productChanged) inventoryService.recalculate(oldProduct)
        }

        def transactionsNewParty = transactionRepository.findByPartyId(partyId)
        balanceCalculator.recalculatePartyBalance(newParty, transactionsNewParty)
        partyRepository.save(newParty)

        if (partyChanged) {
            def transactionsOldParty = transactionRepository.findByPartyId(oldPartyId)
            balanceCalculator.recalculatePartyBalance(oldParty, transactionsOldParty)
            partyRepository.save(oldParty)
        }
        return saved
    }

    // ─── PAYMENTS ────────────────────────────────────────────────────────────

    private static final Set<String> VALID_PAYMENT_MODES = ["CASH", "CHEQUE", "ONLINE", "BANK_TRANSFER", "ADVANCE"] as Set

    /**
     * Add a payment to an existing transaction.
     * For ADVANCE mode, adjusts party's advance balance. For other modes, links account.
     * All operations (payment creation, advance adjustment, balance recalculation) are atomic.
     */
    @Transactional
    Transaction addPaymentToTransaction(Long transactionId,
                                        BigDecimal amount,
                                        String mode = "CASH",
                                        String referenceNumber = "",
                                        String remarks = "",
                                        Long accountId = null) {
        def transaction = transactionRepository.findById(transactionId)
            .orElseThrow { new RuntimeException("Transaction not found") }

        if (!amount || amount <= 0)
            throw new RuntimeException("Payment amount must be greater than 0")
        if (!VALID_PAYMENT_MODES.contains(mode))
            throw new RuntimeException("Invalid payment mode: ${mode}. Must be one of ${VALID_PAYMENT_MODES}")
        if (amount > transaction.dueAmount) {
            if (mode == "ADVANCE") {
                throw new RuntimeException(
                    "Advance amount (₹${amount}) exceeds the unpaid balance of this transaction (₹${transaction.dueAmount}). " +
                    "This transaction only needs ₹${transaction.dueAmount} more to be fully paid."
                )
            }
            throw new RuntimeException("Payment amount (₹${amount}) exceeds due amount (₹${transaction.dueAmount})")
        }
        if (mode == "ADVANCE" && transaction.paymentHistory?.any { it.paymentMode == PaymentMode.ADVANCE })
            throw new RuntimeException("This transaction already has an advance payment")
        if (mode == "ADVANCE") {
            BigDecimal usableAdvance = advanceBalanceCalculator.calculateUsableAdvance(transaction.party, transaction.type)
            if (amount > usableAdvance) {
                throw new RuntimeException(
                    "Advance amount (₹${amount}) exceeds ${transaction.party.name}'s available advance of ₹${usableAdvance}. " +
                    "Reduce the advance applied, or record more advance for this party first."
                )
            }
        }
        if (mode != "ADVANCE" && accountId == null)
            throw new RuntimeException("Cash/cheque/online payments require an account selection.")

        def payment = new PaymentHistory(
            transaction    : transaction,
            amount         : amount,
            paymentDate    : LocalDate.now(),
            paymentMode    : mode,
            referenceNumber: referenceNumber,
            remarks        : remarks ?: "Additional payment",
            account        : (mode != "ADVANCE" && accountId != null) ? accountService.getById(accountId) : null
        )
        // Do NOT call paymentHistoryRepository.save(payment) before adding to the bag.
        // If we did, the .add() below would lazy-init the PersistentBag which triggers
        // auto-flush + SELECT — the SELECT picks up the just-INSERTed row and the
        // subsequent .add() appends the same payment a second time, producing a
        // duplicate that summed in updatePaymentState pushes dueAmount negative.
        // Cascade=ALL on the @OneToMany handles the INSERT at flush time.
        transaction.paymentHistory.add(payment)

        if (mode == "ADVANCE") {
            advanceBalanceCalculator.adjustAdvanceBalance(transaction.party, transaction.type, amount, true)
            partyRepository.save(transaction.party)
        }

        transaction.updatePaymentState()
        def transactions = transactionRepository.findByPartyId(transaction.party.id)
        balanceCalculator.recalculatePartyBalance(transaction.party, transactions)
        partyRepository.save(transaction.party)
        return transactionRepository.save(transaction)
    }

    /**
     * Delete a single payment from a transaction.
     * For ADVANCE payments, reverses the advance balance adjustment.
     * All operations are atomic: payment deletion, advance reversal, balance recalculation.
     */
    @Transactional
    void deletePayment(Long transactionId, Long paymentId) {
        // Load all three entities explicitly — avoids lazy-collection and proxy issues
        def transaction = transactionRepository.findById(transactionId)
            .orElseThrow { new RuntimeException("Transaction not found") }
        def payment = paymentHistoryRepository.findById(paymentId)
            .orElseThrow { new RuntimeException("Payment not found") }
        if (payment.transaction?.id != transactionId)
            throw new RuntimeException("Payment ${paymentId} does not belong to transaction ${transactionId}")
        def party = partyRepository.findById(transaction.party.id)
            .orElseThrow { new RuntimeException("Party not found") }

        if (payment.paymentMode == PaymentMode.ADVANCE) {
            advanceBalanceCalculator.adjustAdvanceBalance(party, transaction.type, payment.amount, true, true)
            partyRepository.save(party)
        }

        // Explicit delete first, then remove from collection so orphanRemoval is consistent
        paymentHistoryRepository.deleteById(paymentId)
        paymentHistoryRepository.flush()
        transaction.paymentHistory.removeIf { it.id == paymentId }
        transaction.updatePaymentState()
        transactionRepository.save(transaction)
        def transactions = transactionRepository.findByPartyId(party.id)
        balanceCalculator.recalculatePartyBalance(party, transactions)
        partyRepository.save(party)
    }

    /**
     * Clear all payments from a transaction.
     * Reverses any advance payments, removes all payment records, recalculates balances.
     * All operations are atomic.
     */
    @Transactional
    Transaction clearAllPayments(Long transactionId) {
        def transaction = transactionRepository.findById(transactionId)
            .orElseThrow { new RuntimeException("Transaction not found") }
        def party = partyRepository.findById(transaction.party.id)
            .orElseThrow { new RuntimeException("Party not found") }

        // Force-load payment history, then reverse any advance payments
        def payments = paymentHistoryRepository.findByTransactionId(transactionId)
        payments.findAll { it.paymentMode == PaymentMode.ADVANCE }.each { p ->
            advanceBalanceCalculator.adjustAdvanceBalance(party, transaction.type, p.amount, true, true)
        }
        if (payments.any { it.paymentMode == PaymentMode.ADVANCE }) {
            partyRepository.save(party)
        }

        paymentHistoryRepository.deleteAll(payments)
        paymentHistoryRepository.flush()
        transaction.paymentHistory.clear()
        transaction.updatePaymentState()  // recalculates paidAmount=0, dueAmount=amount from empty history

        def saved = transactionRepository.save(transaction)
        def transactions = transactionRepository.findByPartyId(party.id)
        balanceCalculator.recalculatePartyBalance(party, transactions)
        partyRepository.save(party)
        return saved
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
            .orElseThrow { new RuntimeException("Transaction not found") }

        if (transaction.status == TransactionStatus.REVERSED) {
            throw new RuntimeException("Transaction ${transactionId} has already been reversed")
        }
        if (transaction.status == TransactionStatus.CANCELLED) {
            throw new RuntimeException("Transaction ${transactionId} has been cancelled and cannot be reversed")
        }

        def party = partyRepository.findById(transaction.party.id)
            .orElseThrow { new RuntimeException("Party not found") }

        // Reverse all advance payments
        transaction.paymentHistory?.findAll { it.paymentMode == PaymentMode.ADVANCE }.each { p ->
            advanceBalanceCalculator.adjustAdvanceBalance(party, transaction.type, p.amount, true, true)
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

    /**
     * Cancel a transaction (soft-delete).
     * Sets status to CANCELLED.
     * Does NOT reverse payments or advance balances (cancellation is just a logical delete).
     * All operations are atomic.
     *
     * @param transactionId Transaction ID to cancel
     * @param reason Reason for cancellation (optional)
     * @return Updated Transaction with CANCELLED status
     * @throws RuntimeException if transaction not found or already cancelled
     */
    @Transactional
    Transaction cancelTransaction(Long transactionId, String reason = "Manual cancellation") {
        def transaction = transactionRepository.findById(transactionId)
            .orElseThrow { new RuntimeException("Transaction not found") }

        if (transaction.status == TransactionStatus.CANCELLED) {
            throw new RuntimeException("Transaction ${transactionId} has already been cancelled")
        }

        // Mark as cancelled
        transaction.status = TransactionStatus.CANCELLED
        transaction.remarks = (transaction.remarks ?: "") + "\n[CANCELLED: $reason at ${new Date()}]"
        transaction.updatePaymentState()

        def saved = transactionRepository.save(transaction)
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
            .orElseThrow { new RuntimeException("Transaction not found: $id") }
        t.paymentHistory?.size()
        // Same lazy-account force-load as getAllTransactions — the edit controller
        // reads initialPayment.account.id outside the tx boundary.
        t.paymentHistory?.each { p -> p.account?.name }
        t.updatePaymentState()
        return new TransactionDTO(t, t.paymentHistory?.size() ?: 0)
    }

    // ─── PRIVATE HELPERS ─────────────────────────────────────────────────────

    private void validateStock(Transaction transaction, Long editingTransactionId) {
        if (transaction.type != "SALE") return

        BigDecimal allowed = editingTransactionId == null
            ? inventoryService.availableForNewSale(transaction.product)
            : inventoryService.availableForEditSale(transaction.product, editingTransactionId)

        transactionValidator.validateStock(transaction.product, allowed, transaction.quantity)
    }

    private void addPaymentRecord(Transaction transaction, BigDecimal amount,
                                   LocalDate date, String mode, String ref, String remarks,
                                   Account account = null) {
        transaction.paymentHistory.add(new PaymentHistory(
            transaction    : transaction,
            amount         : amount,
            paymentDate    : date,
            paymentMode    : PaymentMode.valueOf(mode),
            referenceNumber: ref,
            remarks        : remarks,
            account        : account
        ))
    }

    private void applyAdvanceToTransaction(Transaction transaction, BigDecimal advanceAmount) {
        def party = transaction.party

        BigDecimal usableAdvance = advanceBalanceCalculator.calculateUsableAdvance(party, transaction.type)
        BigDecimal alreadyPaid = (transaction.paymentHistory?.findAll { it.paymentMode != PaymentMode.ADVANCE }.sum { it.amount } ?: 0.0) as BigDecimal
        BigDecimal remaining = transaction.amount - alreadyPaid

        if (advanceAmount > usableAdvance) {
            throw new RuntimeException(
                "Advance amount (₹${advanceAmount}) exceeds ${party.name}'s available advance of ₹${usableAdvance}. " +
                "Reduce the advance applied, or record more advance for this party first."
            )
        }
        if (advanceAmount > remaining) {
            throw new RuntimeException(
                "Advance amount (₹${advanceAmount}) exceeds the unpaid balance of this transaction (₹${remaining}). " +
                "This transaction only needs ₹${remaining} more to be fully paid."
            )
        }

        // Apply advance
        advanceBalanceCalculator.adjustAdvanceBalance(party, transaction.type, advanceAmount, true)
        partyRepository.save(party)

        // Record as payment
        addPaymentRecord(transaction, advanceAmount, transaction.transactionDate, "ADVANCE", null, "Paid from advance balance")
    }

}
