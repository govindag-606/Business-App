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
    @PackageScope final InvoiceSequenceService invoiceSequenceService
    @PackageScope final DocumentService documentService
    @PackageScope final JournalService journalService
    @PackageScope final PartyLedgerAccountService partyLedgerAccountService
    @PackageScope final AccountRepository accountRepository
    @PackageScope final com.trading.app.repository.JournalEntryRepository journalEntryRepository
    @PackageScope final TransactionQueryService transactionQueryService

    TransactionService(TransactionRepository transactionRepository, PartyRepository partyRepository, ProductService productService, InventoryService inventoryService, AccountService accountService, InputValidator inputValidator, BalanceCalculator balanceCalculator, TransactionValidator transactionValidator, PaymentService paymentService, AdvanceService advanceService, FinancialYearService financialYearService, InvoiceSequenceService invoiceSequenceService, DocumentService documentService, JournalService journalService, PartyLedgerAccountService partyLedgerAccountService, AccountRepository accountRepository, com.trading.app.repository.JournalEntryRepository journalEntryRepository, TransactionQueryService transactionQueryService) {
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
        this.journalService = journalService
        this.partyLedgerAccountService = partyLedgerAccountService
        this.accountRepository = accountRepository
        this.journalEntryRepository = journalEntryRepository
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

        // For every way a bill is created: form, bill import, bulk import.
        if (financialYearService.getClosedFinancialYears().contains(transaction.financialYear)) {
            throw new ValidationException(
                "Transaction date ${transaction.transactionDate.toLocalDate()} falls in closed financial year ${transaction.financialYear}.")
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
            paymentService.addPaymentRecord(transaction, initialPayment, transaction.transactionDate.toLocalDate(), "CASH", null, INITIAL_PAYMENT_REMARK, initialPaymentAccount)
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

        postJournalForNewTransaction(saved, initialPayment, initialPaymentAccount)
        // After the vouchers: stock also posts the cost of goods of every sale it touches.
        if (transaction.transactionCategory == TransactionCategory.STOCK) {
            inventoryService.recalculate(transaction.product, closedBefore)
        }
        return saved
    }

    // Phase 1b dual-write: mirror the newly-created Sale / Purchase as a balanced
    // JournalEntry. Collapsed voucher shape (Tally-style — one voucher per invoice,
    // with the initial payment baked in as additional lines):
    //
    //   SALE, no initial payment:
    //     Dr Debtor(party)      amount
    //     Cr Sales              amount
    //
    //   SALE with partial initial payment of P:
    //     Dr Debtor(party)      amount − P
    //     Dr Bank/Cash          P
    //     Cr Sales              amount
    //
    //   PURCHASE, no initial payment:
    //     Dr Purchases          amount
    //     Cr Creditor(party)    amount
    //
    //   PURCHASE with partial payment of P:
    //     Dr Purchases          amount
    //     Cr Creditor(party)    amount − P
    //     Cr Bank/Cash          P
    //
    // Advance payments (paymentMode=ADVANCE) are NOT captured here — Phase 4 adds
    // Customer Advances as a proper LIABILITY account and posts them correctly.
    // Edits route through updateTransaction which deletes the prior journal and
    // calls this method again — stale journals are no longer a concern.
    private void postJournalForNewTransaction(Transaction tx, BigDecimal initialPayment, Account initialPaymentAccount) {
        postMainVoucher(tx, initialPayment, initialPaymentAccount)
            // Cost of goods sold is posted by InventoryService.recalculate, which values the stock.

            // JM1 + A3 (owner-approved 2026-12-30): perpetual inventory IN for a STOCK purchase.
            // Transfer the NET purchase cost (qty × rate − discount, excluding GST) from the
            // Purchases ledger into Inventory (ASSET) so Inventory carries the real asset value
            // and the Purchases ledger nets to zero for pure stock buys.
            //   Dr Inventory (ASSET)  /  Cr Purchases (EXPENSE)   = net taxable
            // Multi-line bills (lineItems) sum taxable values across lines.
            if (tx.type == TransactionType.PURCHASE
                && tx.transactionCategory == TransactionCategory.STOCK) {
                BigDecimal stockValue = taxableValueForStock(tx)
                if (stockValue.signum() > 0) {
                    Account inventory = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("Inventory")
                    Account purchases = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("Purchases")
                    if (inventory != null) {
                        journalService.post(
                            VoucherType.JOURNAL, tx.transactionDate.toLocalDate(),
                            "Stock in: ${tx.product?.name ?: 'items'}${tx.quantity ? ' × ' + tx.quantity : ''}",
                            [ journalService.debit (inventory,     stockValue),
                              journalService.credit(purchases,     stockValue) ],
                            null, "inventoryIn:${tx.id}" as String, tx.financialYear
                        )
                    }
                }
            }
    }

    // Net taxable value a STOCK purchase posts to Inventory — qty × rate − discount, excluding GST.
    // For multi-line bills, sums each line's taxable portion. A3: discount must reduce stock cost.
    private BigDecimal taxableValueForStock(Transaction tx) {
        if (tx.lineItems?.size() > 0) {
            return (tx.lineItems.sum { li ->
                BigDecimal q = (li.quantity ?: 0.0G) as BigDecimal
                BigDecimal r = (li.rate     ?: 0.0G) as BigDecimal
                BigDecimal d = (li.discountAmount ?: 0.0G) as BigDecimal
                (q * r - d).max(0.0G)
            } ?: 0.0G) as BigDecimal
        }
        BigDecimal q = (tx.quantity ?: 0.0G)
        BigDecimal r = (tx.rate ?: 0.0G)
        BigDecimal d = (tx.discountAmount ?: 0.0G)
        return (q * r - d).max(0.0G).setScale(2, java.math.RoundingMode.HALF_UP)
    }

    // The invoice voucher itself (sourceRef "transaction:{id}"), including any initial-payment leg.
    private void postMainVoucher(Transaction tx, BigDecimal initialPayment, Account initialPaymentAccount) {
        String controlName = (tx.type == TransactionType.SALE) ? "Sales" : "Purchases"
            Account controlLedger = accountRepository.findFirstByIsSystemTrueAndAccountHolderName(controlName)
            if (controlLedger == null) {
                throw new IllegalStateException("Chart account '${controlName}' not seeded; cannot post journal for ${tx.type} tx ${tx.id}")
            }
            Account partyLedger = partyLedgerAccountService.getOrCreateForParty(tx.party)

            // GST handling: multi-line invoices carry per-line gstAmount; single-line
            // transactions use tx.gstAmount. When present, post the GST leg against GST
            // Output (sale) / GST Input (purchase) so revenue stays net of tax and the
            // GST liability/credit appears on the Balance Sheet.
            BigDecimal gstTotal = (tx.lineItems?.size() > 0)
                ? ((tx.lineItems.sum { (it.gstAmount ?: 0.0G) } ?: 0.0G) as BigDecimal)
                : (tx.gstAmount ?: 0.0G)
            BigDecimal netAmount = (tx.amount ?: 0.0G) - gstTotal
            BigDecimal totalWithGst = tx.amount ?: 0.0G    // tx.amount already includes GST for multi-line; equals netAmount when no GST
            BigDecimal paid      = initialPayment ?: 0.0G
            BigDecimal remainder = totalWithGst - paid

            Account gstLedger = null
            if (gstTotal.signum() > 0) {
                String gstName = (tx.type == TransactionType.SALE) ? "GST Output" : "GST Input"
                gstLedger = accountRepository.findFirstByIsSystemTrueAndAccountHolderName(gstName)
                if (gstLedger == null) {
                    throw new IllegalStateException("Chart account '${gstName}' not seeded; cannot post GST journal for ${tx.type} tx ${tx.id}")
                }
            }

            List<JournalLine> lines = []
            if (tx.type == TransactionType.SALE) {
                if (remainder.signum() > 0) lines << journalService.debit (partyLedger,            remainder)
                if (paid.signum()      > 0) lines << journalService.debit (initialPaymentAccount, paid)
                lines                                 << journalService.credit(controlLedger,     netAmount)
                if (gstTotal.signum() > 0) lines    << journalService.credit(gstLedger,          gstTotal)
            } else {
                lines << journalService.debit(controlLedger, netAmount)
                if (gstTotal.signum() > 0) lines    << journalService.debit (gstLedger,          gstTotal)   // GST Input is ASSET (ITC receivable)
                if (remainder.signum() > 0) lines << journalService.credit(partyLedger,            remainder)
                if (paid.signum()      > 0) lines << journalService.credit(initialPaymentAccount, paid)
            }

            journalService.post(
                (tx.type == TransactionType.SALE ? VoucherType.SALE : VoucherType.PURCHASE),
                tx.transactionDate.toLocalDate(),
                tx.remarks ?: "${tx.type.name()} — ${tx.party.name}",
                lines,
                tx.invoiceNumber,
                "transaction:${tx.id}" as String,
                tx.financialYear
            )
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

    /**
     * L46d (owner-approved 2026-12-30): bulk-import UPDATE path. Rewrites the
     * narrow set of fields a CSV can touch (quantity/rate/discount/remarks),
     * reapplies GST, recomputes amount, and re-posts the main + COGS +
     * inventoryIn journal legs so balances match the new figures.
     * Closed-FY txns are refused by validateNotClosed().
     */
    @Transactional
    Transaction reimportTransactionFields(Long transactionId,
                                          BigDecimal quantity,
                                          BigDecimal rate,
                                          BigDecimal discountAmount,
                                          String remarks) {
        def tx = transactionRepository.findById(transactionId)
            .orElseThrow { new InvalidTransactionException("Transaction not found: ${transactionId}") }
        validateNotClosed(tx)
        tx.quantity = quantity ?: 0.0G
        tx.rate = rate ?: 0.0G
        tx.discountAmount = discountAmount ?: 0.0G
        tx.remarks = remarks?.trim()
        tx.applyProductGst()
        tx.calculateAmount()
        def saved = transactionRepository.save(tx)
        repostVouchers(saved)
        if (saved.transactionCategory == TransactionCategory.STOCK) inventoryService.recalculate(saved.product)
        return saved
    }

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

        def newParty = partyRepository.findById(partyId)
            .orElseThrow { new InvalidTransactionException("Party not found") }

        def context = detectChanges(transaction, details, partyId)
        validateChanges(transaction, details, context)
        updateCoreFields(transaction, details, context)
        reconcileInitialPayment(transaction, newInitialAmount, initialPaymentAccountId)
        reconcileAdvancePayment(transaction, context, newParty)
        def saved = transactionRepository.save(transaction)
        // Day Book / Balance Sheet follow the edit; stock comes last because it re-costs the sales.
        repostVouchers(saved)
        recalculateInventoriesAndBalances(saved, newParty, context)
        return saved
    }

    // The bill's own vouchers, rebuilt from the bill as it now stands (never from what a form happened to send).
    private void repostVouchers(Transaction tx) {
        deleteJournalForTransaction(tx.id)
        def initial = initialPaymentOf(tx)
        postJournalForNewTransaction(tx, initial?.amount ?: 0.0G, initial?.account)
        def advance = tx.paymentHistory?.find { it.paymentMode == PaymentMode.ADVANCE }
        if (advance?.amount?.signum() > 0) advanceService.postAdvanceApplicationJournal(tx, advance.amount, advance.paymentDate)
    }

    // The payment made while billing: its bank/cash leg sits inside the bill's own voucher. A payment typed in
    // later can carry the same remark, but has its own "payment:{id}" voucher.
    PaymentHistory initialPaymentOf(Transaction tx) {
        tx.paymentHistory?.find {
            it.remarks == INITIAL_PAYMENT_REMARK && it.paymentMode != PaymentMode.ADVANCE &&
                (it.id == null || journalEntryRepository.findBySourceRef("payment:${it.id}" as String).isEmpty())
        }
    }

    private Account moneyAccount(Long accountId) {
        AccountService.requireMoneyAccount(accountService.getById(accountId), "Bill payment")
    }

    private void deleteJournalForTransaction(Long txId) {
        def main        = journalEntryRepository.findBySourceRef("transaction:${txId}" as String)
        def inventoryIn = journalEntryRepository.findBySourceRef("inventoryIn:${txId}" as String)
        def advance     = journalEntryRepository.findBySourceRef("advance:${txId}" as String)
        if (!main.isEmpty())        journalEntryRepository.deleteAll(main)
        if (!inventoryIn.isEmpty()) journalEntryRepository.deleteAll(inventoryIn)
        if (!advance.isEmpty())     journalEntryRepository.deleteAll(advance)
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
        BigDecimal maxInitialAllowed = transaction.amount - otherPaymentsTotal - (transaction.notedAmount ?: 0.0G)

        if (finalInitial > maxInitialAllowed)
            throw new ValidationException("Initial payment (₹${finalInitial}) exceeds remaining transaction amount (₹${maxInitialAllowed})")

        if (finalInitial != oldInitial) {
            def acct = initialPaymentAccountId ? moneyAccount(initialPaymentAccountId) : existing?.account
            if (existing != null) {
                paymentService.statementLines.reopenLinesMatchedTo(existing.id)
                transaction.paymentHistory.removeIf { it.is(existing) }
            }
            if (finalInitial > 0) {
                if (acct == null) throw new ValidationException("Initial payment requires an account selection.")
                paymentService.addPaymentRecord(transaction, finalInitial, transaction.transactionDate.toLocalDate(), "CASH", null, INITIAL_PAYMENT_REMARK, acct)
            }
        } else if (existing != null && initialPaymentAccountId != null && existing.account?.id != initialPaymentAccountId) {
            paymentService.statementLines.reopenLinesMatchedTo(existing.id)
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
        if (initial) repostInvoiceVoucher(transactionId)
    }

    // The initial payment's bank/cash leg sits inside the invoice voucher. COGS, stock-in and
    // advance entries are left alone (re-posting COGS would re-value it).
    private void repostInvoiceVoucher(Long transactionId) {
        def tx = transactionRepository.findById(transactionId).get()
        // An old payment dated in an open year is still deletable; a closed year's voucher is never rewritten.
        if (financialYearService.getClosedFinancialYears().contains(tx.financialYear)) return
        def remaining = initialPaymentOf(tx)
        journalService.deleteBySourceRef("transaction:${transactionId}" as String)
        postMainVoucher(tx, remaining?.amount ?: 0.0G, remaining?.account)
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
        if (discount > t.quantity * t.rate) throw new ValidationException("Discount (₹${discount}) cannot be more than quantity × rate (₹${t.quantity * t.rate}).")
    }

    private void validateStock(Transaction transaction, Long editingTransactionId) {
        if (transaction.type != TransactionType.SALE) return

        BigDecimal allowed = editingTransactionId == null
            ? inventoryService.availableForNewSale(transaction.product)
            : inventoryService.availableForEditSale(transaction.product, editingTransactionId)

        transactionValidator.validateStock(transaction.product, allowed, transaction.quantity)
    }
    Long countTransactionsForUser() {
        transactionQueryService.countTransactionsForUser()
    }
}
