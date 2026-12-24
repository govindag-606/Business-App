package com.trading.app.service
import groovy.transform.PackageScope
import com.trading.app.exception.InvalidTransactionException

import com.trading.app.exception.ValidationException
import com.trading.app.entity.ledger.CashPayment
import com.trading.app.entity.ledger.JournalLine
import com.trading.app.entity.ledger.VoucherType
import com.trading.app.entity.party.Party
import com.trading.app.entity.ledger.PaymentType
import com.trading.app.entity.ledger.PaymentMode
import com.trading.app.dto.CashPaymentDTO
import com.trading.app.repository.CashPaymentRepository
import com.trading.app.repository.PartyRepository
import com.trading.app.repository.TransactionRepository
import com.trading.app.security.TenantContext
import com.trading.app.service.AdvanceBalanceCalculator
import com.trading.app.util.InputValidator
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class CashPaymentService {

    private static final Logger log = LoggerFactory.getLogger(CashPaymentService.class)

    @PackageScope final CashPaymentRepository cashPaymentRepository
    @PackageScope final PartyRepository partyRepository
    @PackageScope final TransactionRepository transactionRepository
    @PackageScope final AdvanceBalanceCalculator advanceBalanceCalculator
    @PackageScope final InputValidator inputValidator
    @PackageScope final JournalService journalService
    @PackageScope final PartyLedgerAccountService partyLedgerAccountService
    @PackageScope final ChartOfAccountsSeeder chartOfAccountsSeeder
    @PackageScope final FinancialYearService financialYearService

    CashPaymentService(CashPaymentRepository cashPaymentRepository, PartyRepository partyRepository, TransactionRepository transactionRepository, AdvanceBalanceCalculator advanceBalanceCalculator, InputValidator inputValidator, JournalService journalService, PartyLedgerAccountService partyLedgerAccountService, ChartOfAccountsSeeder chartOfAccountsSeeder, FinancialYearService financialYearService) {
        this.cashPaymentRepository = cashPaymentRepository
        this.partyRepository = partyRepository
        this.transactionRepository = transactionRepository
        this.advanceBalanceCalculator = advanceBalanceCalculator
        this.inputValidator = inputValidator
        this.journalService = journalService
        this.partyLedgerAccountService = partyLedgerAccountService
        this.chartOfAccountsSeeder = chartOfAccountsSeeder
        this.financialYearService = financialYearService
    }

    // Reject writes whose paymentDate falls in a closed financial year — mirrors the
    // guard enforced by ExpenseService/IncomeService/TransactionService.
    private void assertFyNotClosed(CashPayment payment) {
        if (payment.paymentDate == null) return
        String fy = financialYearService.calculateFinancialYear(payment.paymentDate)
        if (financialYearService.getClosedFinancialYears().contains(fy)) {
            throw new ValidationException(
                "Cannot record cash payment in closed financial year ${fy}. " +
                "Only adjustments to open years are allowed."
            )
        }
    }

    /**
     * Record a cash payment with advance balance mutation.
     * Used internally by PartyService when creating opening balance.
     * Party mutation is handled atomically by caller within its transaction.
     */
    @Transactional
    CashPayment createCashPaymentWithAdvanceUpdate(CashPayment payment, Party party) {
        // Set tenant ID from current security context
        Long currentUserId = TenantContext.getUserId()
        if (currentUserId == null || currentUserId == -1L) {
            throw new IllegalStateException("No tenant context available for cash payment creation")
        }
        payment.ownerUserId = currentUserId
        if (payment.account?.type == com.trading.app.entity.account.AccountType.LIABILITY)
            throw new ValidationException(
                "Cash payments cannot be booked against a LIABILITY account ('${payment.account.accountHolderName}'). " +
                "Repay loans via 'Transfer between my accounts' instead.")
        inputValidator.validateAmount(payment.amount)
        assertFyNotClosed(payment)

        // Per-party max-transaction sanity cap (prevents ₹10 Cr / ₹10 L typos). 0 = no cap.
        // Skip for opening balance mirror (that's a historical figure, not a new entry).
        if (payment.paymentMode != PaymentMode.OPENING &&
            !party.isWithinMaxTransactionAmount(payment.amount)) {
            throw new ValidationException(
                "Payment of ₹${payment.amount} exceeds the per-party cap for " +
                "'${party.name}' (₹${party.maxTransactionAmount}). " +
                "Raise the party's cap on the party edit page if this is intentional."
            )
        }

        // The journal must hit the advance account this branch moves, decided here before the
        // party fields change (refund vs new advance depends on advanceReceived *before* this payment).
        String advanceAccountName
        if (payment.type == PaymentType.RECEIVED) {
            advanceBalanceCalculator.recordReceived(party, payment.amount)
            advanceAccountName = CUSTOMER_ADVANCES
        } else if ((party.advanceReceived ?: 0.0G) > 0) {
            // PAID payment with outstanding received advance → repayment, not new advance given
            advanceBalanceCalculator.refundReceived(party, payment.amount)
            advanceAccountName = CUSTOMER_ADVANCES
        } else {
            advanceBalanceCalculator.recordGiven(party, payment.amount)
            advanceAccountName = SUPPLIER_ADVANCES
        }

        // Persist the updated party balance
        partyRepository.save(party)

        payment.party = party
        def saved = cashPaymentRepository.save(payment)
        postJournalForCashPayment(saved, advanceAccountName)
        return saved
    }

    @Transactional(readOnly = true)
    List<CashPaymentDTO> getAllCashPayments() {
        def payments = cashPaymentRepository.findAllByOrderByPaymentDateDesc()
        // Force-load LAZY @ManyToOne associations — templates (cash-payments.html)
        // render payment.party.name; OSIV is off so post-return access would fail.
        payments.each { p ->
            p.party?.name
            p.account?.accountHolderName
        }
        return payments.collect { new CashPaymentDTO(it) }
    }

    /**
     * Calculate how much advance is available for a transaction (for the UI).
     * SALE consumes party.advanceReceived; PURCHASE consumes party.advanceGiven.
     * See AdvanceBalanceCalculator and glossary#inv-usable-adv.
     * The edit path passes transactionId so the already-applied ADVANCE row is excluded
     * from the available pool (prevents double-counting while the user tweaks the field).
     */
    @Transactional(readOnly = true)
    Map calculateAvailableAdvance(Long partyId, BigDecimal dueAmount,
                                  String transactionType, Long transactionId = null) {
        def party = partyRepository.findById(partyId)
            .orElseThrow { new InvalidTransactionException("Party not found: $partyId") }

        BigDecimal existingAdvance = 0.0
        if (transactionId) {
            def transaction = transactionRepository.findById(transactionId).orElse(null)
            // Touch the LAZY paymentHistory inside the tx; this method runs read-only
            // but the lookup below would fail with no session if @Transactional is missing.
            existingAdvance = transaction?.paymentHistory
                ?.find { it.paymentMode == PaymentMode.ADVANCE }?.amount ?: 0.0
        }

        return advanceBalanceCalculator.calculateAvailableAdvance(party, transactionType, dueAmount, existingAdvance)
    }

    static final String CUSTOMER_ADVANCES = "Customer Advances"
    static final String SUPPLIER_ADVANCES = "Supplier Advances"

    // Dual-write: mirror the CashPayment as a balanced JournalEntry.
    //
    // A party-level cash payment (cash form, opening balance, reconciliation adjustment) is an
    // advance in the business model, so its journal sits in the advance account the same business
    // branch touched — the account AdvanceService draws from when the advance is applied to a bill:
    //   RECEIVED                           →  Dr <money side>       / Cr Customer Advances
    //   PAID, repaying a received advance  →  Dr Customer Advances  / Cr <money side>
    //   PAID, new advance given            →  Dr Supplier Advances  / Cr <money side>
    // Money side is the bank/cash account. An OPENING balance moves no money, so it mirrors
    // AccountService.postOpeningCapitalJournal: owed goods (liability) → Opening Balance Equity,
    // goods owed to us (asset) → Capital A/c.
    //
    // Errors propagate (no silent try/catch) — a journal post failure rolls back the
    // source save, surfacing dual-write bugs instead of hiding them.
    private void postJournalForCashPayment(CashPayment payment, String advanceAccountName) {
        chartOfAccountsSeeder.ensureSeededForCurrentTenant()
        BigDecimal amount = payment.amount
        boolean received = payment.type == PaymentType.RECEIVED
        boolean opening = payment.paymentMode == PaymentMode.OPENING

        def moneySide = opening
            ? requireSystemAccount(received ? "Opening Balance Equity" : "Capital A/c")
            : payment.account
        if (moneySide == null) {
            throw new ValidationException(
                "Cash payment requires an account selection — balances cannot reconcile without it."
            )
        }

        def counterSide = requireSystemAccount(advanceAccountName)

        List<JournalLine> lines = received
            ? [ journalService.debit (moneySide,   amount), journalService.credit(counterSide, amount) ]
            : [ journalService.debit (counterSide, amount), journalService.credit(moneySide,   amount) ]
        VoucherType voucherType = opening ? VoucherType.JOURNAL
            : (received ? VoucherType.RECEIPT : VoucherType.PAYMENT)

        journalService.post(
            voucherType,
            payment.paymentDate,
            payment.description ?: "${payment.paymentMode.name()} ${payment.type.name().toLowerCase()} — ${payment.party.name}",
            lines,
            null,
            "cashPayment:${payment.id}" as String,
            null
        )
    }

    private com.trading.app.entity.account.Account requireSystemAccount(String name) {
        def account = findSystemAccount(name)
        if (account == null) {
            throw new ValidationException(
                "Chart of accounts not seeded: '${name}' missing. Restart app to run ChartOfAccountsSeeder."
            )
        }
        return account
    }

    private com.trading.app.entity.account.Account findSystemAccount(String name) {
        // Package-level access to AccountRepository is via PartyLedgerAccountService —
        // but we need findAll here; inject AccountRepository directly to keep this O(1)-ish.
        partyLedgerAccountService.accountRepository.findAll().find {
            it.isSystem && it.accountHolderName == name
        }
    }

}
