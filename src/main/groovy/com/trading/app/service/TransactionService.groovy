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
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.time.LocalDateTime

@Service
class TransactionService {

    private static final Logger log = LoggerFactory.getLogger(TransactionService.class)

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
    @PackageScope final InvoiceSequenceService invoiceSequenceService
    @PackageScope final DocumentService documentService
    @PackageScope final BillVoucherService billVoucherService
    @PackageScope final TransactionQueryService transactionQueryService

    TransactionService(TransactionRepository transactionRepository, PartyRepository partyRepository, ProductService productService, InventoryService inventoryService, AccountService accountService, InputValidator inputValidator, BalanceCalculator balanceCalculator, TransactionValidator transactionValidator, PaymentService paymentService, AdvanceService advanceService, FinancialYearService financialYearService, InvoiceSequenceService invoiceSequenceService, DocumentService documentService, BillVoucherService billVoucherService, TransactionQueryService transactionQueryService) {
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
        this.invoiceSequenceService = invoiceSequenceService
        this.documentService = documentService
        this.billVoucherService = billVoucherService
        this.transactionQueryService = transactionQueryService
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
                                  Long initialPaymentAccountId = null,
                                  boolean enforceSaleNumber = true) {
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
            validateGoods(transaction)
            validateStock(transaction, null)
        }

        transaction.validatePartyTypeConstraints()   // here for its clear message; the entity repeats it on save

        // Safety-net: customerName is NOT NULL on the entity. Controllers already snapshot it from
        // party.name (regular) or form input (walk-in); this fallback covers internal callers
        // (schedulers, bill import, tests) that construct a Transaction without touching it.
        if (!transaction.customerName?.trim()) {
            transaction.customerName = transaction.party.name
        }

        transaction.applyProductGst()
        transaction.calculateAmount()

        // Per-party transaction amount cap (sanity check against ₹10 Cr vs ₹10 L typos). null = no cap; 0 = zero cap.
        if (!transaction.party.isWithinMaxTransactionAmount(transaction.amount)) {
            throw new ValidationException(
                "Transaction amount ₹${transaction.amount} exceeds the cap for '${transaction.party.name}' " +
                "(₹${transaction.party.maxTransactionAmount}). Raise the cap on the party edit page if intentional."
            )
        }

        // Auto-calculate financial year based on transaction date
        if (!transaction.financialYear) {
            transaction.financialYear = financialYearService.calculateFinancialYear(transaction.transactionDate.toLocalDate())
        }

        // For every way a bill is created: form and bill import.
        if (financialYearService.isClosed(transaction.financialYear)) {
            throw new ValidationException(
                "Transaction date ${transaction.transactionDate.toLocalDate()} falls in closed financial year ${transaction.financialYear}.")
        }

        // Manual entry only: take the per-year allocation lock (no write), check a typed sale number under
        // it, and only then allocate — two sales saved at once cannot both pass, and a refused duplicate
        // consumes no number and leaves every row unchanged. Bill import shares one number across its own
        // lines by design (it warns instead), so it passes enforceSaleNumber = false.
        if (enforceSaleNumber) {
            invoiceSequenceService.lockForFinancialYear(transaction.financialYear)
            transactionValidator.validateSaleNumber(transaction)
        }
        // Allocate a monotonic per-FY sequence number. Only on first insert — edits never reassign.
        if (transaction.fySequence == null) {
            transaction.fySequence = invoiceSequenceService.nextForFinancialYear(transaction.financialYear)
        }

        def closedBefore = inventoryService.closedYearCosts(transaction.product)
        BigDecimal initialPayment = transaction.initialPayment ?: 0.0G

        inputValidator.validateAmount(initialPayment, true)

        Account initialPaymentAccount = null
        if (initialPayment > 0) {
            if (initialPaymentAccountId == null)
                throw new ValidationException("Initial payment requires an account selection.")
            initialPaymentAccount = moneyAccount(initialPaymentAccountId)
            // Paid at the time of the invoice, so it carries the invoice date (bill import can back-date).
            // The instrument follows the account, so a bank receipt is not recorded as cash.
            paymentService.addPaymentRecord(transaction, initialPayment, transaction.transactionDate.toLocalDate(), AccountService.defaultModeFor(initialPaymentAccount).name(), null, BillVoucherService.INITIAL_PAYMENT_REMARK, initialPaymentAccount)
            transaction.initialPayment = 0.0G  // materialized into PaymentHistory; drop the carrier
        }

        def saved = transactionRepository.save(transaction)

        // Apply advance if provided at creation time
        if (advanceAmount && advanceAmount > 0) {
            advanceService.applyAdvanceToTransaction(saved, advanceAmount)
            transactionRepository.save(saved)  // Persist advance PaymentHistory that was added to the collection
        }

        def transactions = transactionRepository.findByPartyId(transaction.party.id)
        balanceCalculator.recalculatePartyBalance(transaction.party, transactions)
        partyRepository.save(transaction.party)

        billVoucherService.post(saved, initialPayment, initialPaymentAccount)
        // After the vouchers: stock also posts the cost of goods of every sale it touches.
        if (transaction.transactionCategory == TransactionCategory.STOCK) {
            inventoryService.recalculate(transaction.product, closedBefore)
        }
        return saved
    }

    /**
     * Prevent editing of closed transactions.
     * Throw exception if attempting to modify a transaction locked by financial year closing.
     */
    private void validateNotClosed(Transaction transaction) {
        if (financialYearService.isClosed(transaction.financialYear)) {
            throw new InvalidTransactionException(
                "Cannot edit transaction ${transaction.invoiceNumber}: financial year ${transaction.financialYear} is closed. " +
                "Only adjustments are allowed."
            )
        }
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
                                  Long initialPaymentAccountId = null) {
        def transaction = transactionRepository.findById(transactionId)
            .orElseThrow { new InvalidTransactionException("Transaction not found") }
        validateNotClosed(transaction)  // Prevent editing closed FY transactions
        if (transaction.cancelledAt != null)
            throw new ValidationException("This bill is cancelled and can no longer be changed. Enter a new bill instead.")

        def newParty = partyRepository.findById(partyId)
            .orElseThrow { new InvalidTransactionException("Party not found") }

        def context = detectChanges(transaction, details, partyId)
        validateChanges(transaction, details, context)
        updateCoreFields(transaction, details, context)
        reconcileInitialPayment(transaction, newInitialAmount, initialPaymentAccountId)
        reconcileAdvancePayment(transaction, context, newParty)
        def saved = transactionRepository.save(transaction)
        // Day Book / Balance Sheet follow the edit; stock comes last because it re-costs the sales.
        billVoucherService.repost(saved)
        recalculateInventoriesAndBalances(saved, newParty, context)
        return saved
    }

    PaymentHistory initialPaymentOf(Transaction tx) {
        billVoucherService.initialPaymentOf(tx)
    }

    private Account moneyAccount(Long accountId) {
        AccountService.requireMoneyAccount(accountService.getById(accountId), "Bill payment")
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
            closedBefore: inventoryService.closedYearCosts(details.product ?: oldProduct),
            closedBeforeOldProduct: inventoryService.closedYearCosts(oldProduct),
            partyChanged: oldParty.id != newPartyId,
            typeChanged: oldType != details.type
        ]
    }

    private void validateChanges(Transaction transaction, Transaction details, Map context) {
        if (context.typeChanged) {
            throw new ValidationException("Transaction type cannot be changed after creation. Type is ${context.originalType}; cannot change to ${details.type}")
        }
        if (context.partyChanged) {
            throw new ValidationException("Party cannot be changed after creation.")
        }
        if (transaction.transactionCategory != TransactionCategory.CASH_ONLY) {
            validateGoods(details)
            validateStock(details, transaction.id)
            validatePurchaseReduction(transaction, details, context)
        }
        LocalDate oldDate = transaction.transactionDate.toLocalDate(), newDate = details.transactionDate?.toLocalDate()
        def advance = transaction.paymentHistory.find { it.paymentMode == PaymentMode.ADVANCE && it.paymentDate == oldDate }      // moves with the bill
        if (advance && newDate?.isBefore(oldDate)) advanceService.requireAdvanceOn(newDate, transaction, advance.amount, advance)
        def notes = balanceCalculator.noteRepository?.findByOriginalTransactionId(transaction.id)
        if (notes) {
            BigDecimal returned = notes.sum { it.quantity }
            context.notedGst = notes.sum { it.gstAmount }
            if (context.productChanged)
                throw new ValidationException("This bill has note ${notes[0].noteNumber}, so its product can no longer be changed.")
            if (details.quantity < returned)
                throw new ValidationException("Quantity cannot be below the ${returned} already returned with notes on this bill.")
        }
        details.validatePartyTypeConstraints()
    }

    private void validatePurchaseReduction(Transaction transaction, Transaction details, Map context) {
        if (transaction.type != TransactionType.PURCHASE || context.productChanged) return      // swapped: recalculate checks both
        BigDecimal onHand = inventoryService.getQuantity(context.oldProduct)
        if (transaction.quantity - details.quantity > onHand)
            throw new ValidationException("Cannot reduce purchase quantity: only ${onHand} of it is still in stock. Minimum required: ${transaction.quantity - onHand}")
    }

    private void updateCoreFields(Transaction transaction, Transaction details, Map context) {
        BigDecimal newDiscount = details.discountAmount ?: 0.0G
        boolean taxableChanged = context.productChanged ||
            transaction.quantity?.compareTo(details.quantity) != 0 ||
            transaction.rate?.compareTo(details.rate) != 0 ||
            (transaction.discountAmount ?: 0.0G).compareTo(newDiscount) != 0
        transaction.quantity = details.quantity
        transaction.rate = details.rate
        transaction.discountAmount = newDiscount
        transaction.type = details.type
        applyDateChange(transaction, details.transactionDate)
        transaction.paymentTerms = details.paymentTerms
        transaction.dueDate = details.dueDate
        transaction.ewayBillNumber = details.ewayBillNumber
        if (context.productChanged) transaction.product = details.product
        // GST is recomputed only when the taxable value or product changes, so editing remarks on an
        // old invoice keeps the GST it was issued with even if the product's rate changed since.
        if (taxableChanged) transaction.applyProductGst()
        BigDecimal newAmount = transaction.calculateAmount() as BigDecimal
        BigDecimal noted = transaction.notedAmount ?: 0.0G
        if (newAmount < noted) {
            throw new ValidationException("Updated amount ₹${newAmount} is below the ₹${noted} of credit/debit notes already given on this bill.")
        }
        if ((transaction.gstAmount ?: 0.0G) < (context.notedGst ?: 0.0G)) {
            throw new ValidationException("GST of ₹${transaction.gstAmount} is below the ₹${context.notedGst} already given back with notes on this bill.")
        }
        if (!transaction.party.isWithinMaxTransactionAmount(newAmount)) {
            throw new ValidationException(
                "Updated amount ₹${newAmount} exceeds the cap for '${transaction.party.name}' " +
                "(₹${transaction.party.maxTransactionAmount}). Raise the cap on the party edit page if intentional."
            )
        }
        transaction.invoiceNumber = details.invoiceNumber
        transaction.vehicleNumber = details.vehicleNumber
        transaction.remarks = details.remarks
        transaction.shippingAddress = details.shippingAddress
        transaction.dispatchFrom = details.dispatchFrom
        if (details.customerName != null) transaction.customerName = details.customerName
        transaction.customerPhone = details.customerPhone
        if (details.notes != null) {
            transaction.notes = details.notes
            transaction.notesUpdatedAt = details.notesUpdatedAt ?: new Date()
        }
        transaction.calculateAmount()
    }

    // The invoice number is {FY}/{sequence}, so a date may only move inside its financial year.
    // Initial and advance payments are dated with the invoice and move with it.
    private void applyDateChange(Transaction transaction, LocalDateTime newDateTime) {
        LocalDate oldDate = transaction.transactionDate.toLocalDate()
        LocalDate newDate = newDateTime?.toLocalDate()
        if (newDate == null || newDate == oldDate) return
        String fy = transaction.financialYear ?: financialYearService.calculateFinancialYear(oldDate)
        if (financialYearService.calculateFinancialYear(newDate) != fy)
            throw new ValidationException("Transaction date must stay within financial year ${fy}.")
        def initial = initialPaymentOf(transaction)
        def withInvoice = transaction.paymentHistory.findAll {
            it.paymentDate == oldDate && (it.is(initial) || it.paymentMode == PaymentMode.ADVANCE)
        }
        def earlier = transaction.paymentHistory.find { !withInvoice.contains(it) && it.paymentDate?.isBefore(newDate) }
        if (earlier)
            throw new ValidationException("Transaction date cannot be after a payment already dated ${earlier.paymentDate}.")
        def note = balanceCalculator.noteRepository?.findByOriginalTransactionId(transaction.id)?.find { it.noteDate.isBefore(newDate) }
        if (note)
            throw new ValidationException("Transaction date cannot be after its note ${note.noteNumber}, dated ${note.noteDate}.")
        withInvoice.each { it.paymentDate = newDate }
        transaction.transactionDate = newDateTime
    }

    private void reconcileInitialPayment(Transaction transaction, BigDecimal newInitialAmount, Long initialPaymentAccountId) {
        def existing = initialPaymentOf(transaction)
        BigDecimal oldInitial = existing?.amount ?: 0.0G
        BigDecimal finalInitial = newInitialAmount != null ? newInitialAmount : oldInitial
        BigDecimal otherPaymentsTotal = transaction.paymentHistory?.findAll { !it.is(existing) }?.sum { it.amount } ?: 0.0G
        BigDecimal maxInitialAllowed = transaction.amount - otherPaymentsTotal
        // A note given after the bill was paid puts the customer ahead; it only limits taking more money.
        if (finalInitial > oldInitial) maxInitialAllowed -= (transaction.notedAmount ?: 0.0G)

        if (finalInitial > maxInitialAllowed)
            throw new ValidationException("Initial payment (₹${finalInitial}) exceeds remaining transaction amount (₹${maxInitialAllowed})")

        if (finalInitial != oldInitial) {
            def acct = initialPaymentAccountId ? moneyAccount(initialPaymentAccountId) : existing?.account
            if (existing != null) {
                transaction.paymentHistory.removeIf { it.is(existing) }
            }
            if (finalInitial > 0) {
                if (acct == null) throw new ValidationException("Initial payment requires an account selection.")
                paymentService.addPaymentRecord(transaction, finalInitial, transaction.transactionDate.toLocalDate(), AccountService.defaultModeFor(acct).name(), null, BillVoucherService.INITIAL_PAYMENT_REMARK, acct)
            }
        } else if (existing != null && initialPaymentAccountId != null && existing.account?.id != initialPaymentAccountId) {
            existing.account = moneyAccount(initialPaymentAccountId)   // account-only edit
        }
    }

    private void reconcileAdvancePayment(Transaction transaction, Map context, Party newParty) {
        // ponytail: advance is never auto-applied via edit (removed from UI).
        // Legacy ADVANCE rows must still be reversible on party-change — but party-change
        // is itself rejected upstream today, so this branch is dormant. Kept defensive
        // for the day the party-change guard is relaxed (e.g. admin reassignment).
        BigDecimal oldAdvance = context.existingAdvance
        if (oldAdvance > 0 && context.partyChanged) {
            advanceService.reverseAdvanceOnTransaction(context.oldParty, context.originalType, oldAdvance)
            transaction.clearAdvancePayments()
        }

        if (context.partyChanged) transaction.party = newParty

        transaction.updatePaymentState()
    }

    private void recalculateInventoriesAndBalances(Transaction transaction, Party newParty, Map context) {
        if (transaction.transactionCategory == TransactionCategory.STOCK) {
            def products = [[transaction.product, context.closedBefore]]
            if (context.productChanged) products << [context.oldProduct, context.closedBeforeOldProduct]
            // Always the lower id first, so two edits that swap the same two products do not block each other.
            products.sort { it[0].id }.each { product, closedBefore -> inventoryService.recalculate(product, closedBefore) }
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
     * Back-compat facade — external callers (WebController) still
     * call addPaymentToTransaction / deletePayment / addPaymentRecord
     * on TransactionService. The actual implementation lives in PaymentService.
     */
    Transaction addPaymentToTransaction(Long transactionId,
                                        BigDecimal amount,
                                        String mode = "CASH",
                                        String referenceNumber = "",
                                        String remarks = "",
                                        Long accountId = null,
                                        LocalDate paymentDate = null) {
        return paymentService.addPaymentToTransaction(transactionId, amount, mode, referenceNumber, remarks, accountId, paymentDate)
    }

    /**
     * Delete payment and reverse any advance. Must be atomic: if reversal fails,
     * payment deletion rolls back. @Transactional ensures payment deletion and
     * advance reversal run in the same transaction (both use propagation=REQUIRED).
     */
    @Transactional
    void deletePayment(Long transactionId, Long paymentId) {
        boolean initial = transactionRepository.findById(transactionId).map { initialPaymentOf(it)?.id == paymentId }.orElse(false)
        def reversal = paymentService.deletePayment(transactionId, paymentId)
        reversal.ifPresent { r ->
            advanceService.reverseAdvanceOnTransaction(r.party, r.transactionType, r.amount)
        }
        if (initial) billVoucherService.repostInvoiceVoucher(transactionRepository.findById(transactionId).get())
    }

    void addPaymentRecord(Transaction transaction, BigDecimal amount,
                          LocalDate date, String mode, String ref, String remarks,
                          Account account = null) {
        paymentService.addPaymentRecord(transaction, amount, date, mode, ref, remarks, account)
    }

    // ─── QUERIES ─────────────────────────────────────────────────────────────
    // NEW7: logic lives in TransactionQueryService; these are thin delegators so existing
    // callers (TransactionController, TransactionPaymentController, …) need no change.

    List<TransactionDTO> getAllTransactions() {
        transactionQueryService.getAllTransactions()
    }

    Transaction findById(Long id) {
        transactionQueryService.findById(id)
    }

    TransactionDTO getById(Long id) {
        transactionQueryService.getById(id)
    }

    List<TransactionDTO> findByDateRange(LocalDate fromDate, LocalDate toDate) {
        transactionQueryService.findByDateRange(fromDate, toDate)
    }

    // ─── PRIVATE HELPERS ─────────────────────────────────────────────────────

    private void validateGoods(Transaction t) {
        inputValidator.validateQuantity(t.quantity)
        inputValidator.validateRate(t.rate)
        BigDecimal discount = t.discountAmount ?: 0.0G
        if (discount.signum() < 0) throw new ValidationException("Discount cannot be negative.")
        inputValidator.validateTwoDecimals(discount, "Discount")
        if (discount > t.quantity * t.rate) throw new ValidationException("Discount (₹${discount}) cannot be more than quantity × rate (₹${t.quantity * t.rate}).")
    }

    private void validateStock(Transaction transaction, Long editingTransactionId) {
        if (transaction.type != TransactionType.SALE) return

        BigDecimal allowed = editingTransactionId == null
            ? inventoryService.availableForNewSale(transaction.product)
            : inventoryService.availableForEditSale(transaction.product, editingTransactionId)

        transactionValidator.validateStock(transaction.product, allowed, transaction.quantity)
    }
}
