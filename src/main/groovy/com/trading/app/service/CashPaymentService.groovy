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
     * Record a cash payment or opening balance entry.
     * IMPORTANT: This method creates the payment record ONLY.
     * It does NOT mutate party state — that is handled by PartyService.
     * This breaks the circular dependency between services.
     *
     * Caller (PartyService) is responsible for:
     * • Validating advance limits
     * • Mutating party.advanceBalance
     * • Saving the party
     */
    @Transactional
    CashPayment createCashPayment(CashPayment payment) {
        // Set tenant ID from current security context
        Long currentUserId = TenantContext.getUserId()
        if (currentUserId == null || currentUserId == -1L) {
            throw new IllegalStateException("No tenant context available for cash payment creation")
        }
        payment.ownerUserId = currentUserId
        if (payment.account?.type == com.trading.app.entity.account.AccountType.LIABILITY)
            throw new com.trading.app.exception.ValidationException(
                "Cash payments cannot be booked against a LIABILITY account ('${payment.account.accountHolderName}'). " +
                "Repay loans via 'Transfer between my accounts' instead.")
        inputValidator.validateAmount(payment.amount)
        inputValidator.validateDescription(payment.description, "Description")
        assertFyNotClosed(payment)
        def saved = cashPaymentRepository.save(payment)
        postJournalForCashPayment(saved)
        return saved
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

        if (payment.type == PaymentType.RECEIVED) {
            advanceBalanceCalculator.recordReceived(party, payment.amount)
        } else if ((party.advanceReceived ?: 0.0G) > 0) {
            // PAID payment with outstanding received advance → repayment, not new advance given
            advanceBalanceCalculator.refundReceived(party, payment.amount)
        } else {
            advanceBalanceCalculator.recordGiven(party, payment.amount)
        }

        // Persist the updated party balance
        partyRepository.save(party)

        payment.party = party
        def saved = cashPaymentRepository.save(payment)
        postJournalForCashPayment(saved)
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

    // Dual-write: mirror the CashPayment as a balanced JournalEntry.
    //
    //   paymentMode = CASH, type = RECEIVED  →  Dr <account>            / Cr <party-ledger>
    //   paymentMode = CASH, type = PAID      →  Dr <party-ledger>       / Cr <account>
    //   paymentMode = OPENING, RECEIVED      →  Dr <party-ledger>       / Cr Capital A/c
    //   paymentMode = OPENING, PAID          →  Dr Capital A/c          / Cr <party-ledger>
    //   paymentMode = ADVANCE, RECEIVED      →  Dr <account>            / Cr Customer Advances (liability — we owe goods)
    //   paymentMode = ADVANCE, PAID          →  Dr Supplier Advances    / Cr <account>        (asset — supplier owes us goods)
    //
    // ADVANCE is NOT booked against the party-ledger — it's a general liability/asset that
    // gets reclassified when applied to a specific invoice (see AdvanceService.applyAdvanceToTransaction).
    //
    // Errors propagate (no silent try/catch) — a journal post failure rolls back the
    // source save, surfacing dual-write bugs instead of hiding them.
    private void postJournalForCashPayment(CashPayment payment) {
        chartOfAccountsSeeder.ensureSeededForCurrentTenant()
        BigDecimal amount = payment.amount

        List<JournalLine> lines
        VoucherType voucherType
        if (payment.paymentMode == PaymentMode.OPENING) {
            def partyLedger = partyLedgerAccountService.getOrCreateForParty(payment.party)
            def capital = findSystemAccount("Capital A/c")
            if (capital == null) {
                throw new ValidationException(
                    "Chart of accounts not seeded: 'Capital A/c' missing. Restart app to run ChartOfAccountsSeeder."
                )
            }
            lines = (payment.type == PaymentType.RECEIVED)
                ? [ journalService.debit (partyLedger, amount), journalService.credit(capital,    amount) ]
                : [ journalService.debit (capital,    amount),  journalService.credit(partyLedger, amount) ]
            voucherType = VoucherType.JOURNAL
        } else if (payment.paymentMode == PaymentMode.ADVANCE) {
            if (payment.account == null) {
                throw new ValidationException(
                    "Advance payment requires an account selection — balances cannot reconcile without it."
                )
            }
            String advanceAccountName = (payment.type == PaymentType.RECEIVED) ? "Customer Advances" : "Supplier Advances"
            def advanceLedger = findSystemAccount(advanceAccountName)
            if (advanceLedger == null) {
                throw new ValidationException(
                    "Chart of accounts not seeded: '${advanceAccountName}' missing. Restart app to run ChartOfAccountsSeeder."
                )
            }
            lines = (payment.type == PaymentType.RECEIVED)
                ? [ journalService.debit (payment.account, amount), journalService.credit(advanceLedger,  amount) ]
                : [ journalService.debit (advanceLedger,  amount),  journalService.credit(payment.account, amount) ]
            voucherType = (payment.type == PaymentType.RECEIVED) ? VoucherType.RECEIPT : VoucherType.PAYMENT
        } else {
            // paymentMode = CASH — needs a real bank/cash account to balance against.
            def partyLedger = partyLedgerAccountService.getOrCreateForParty(payment.party)
            if (payment.account == null) {
                throw new ValidationException(
                    "Cash payment requires an account selection — balances cannot reconcile without it."
                )
            }
            lines = (payment.type == PaymentType.RECEIVED)
                ? [ journalService.debit (payment.account, amount), journalService.credit(partyLedger,    amount) ]
                : [ journalService.debit (partyLedger,    amount),  journalService.credit(payment.account, amount) ]
            voucherType = (payment.type == PaymentType.RECEIVED) ? VoucherType.RECEIPT : VoucherType.PAYMENT
        }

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

    private com.trading.app.entity.account.Account findSystemAccount(String name) {
        // Package-level access to AccountRepository is via PartyLedgerAccountService —
        // but we need findAll here; inject AccountRepository directly to keep this O(1)-ish.
        partyLedgerAccountService.accountRepository.findAll().find {
            it.isSystem && it.accountHolderName == name
        }
    }

}
