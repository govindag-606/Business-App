package com.trading.app.service
import groovy.transform.PackageScope
import com.trading.app.exception.InvalidTransactionException

import com.trading.app.exception.ValidationException
import com.trading.app.entity.ledger.CashPayment
import com.trading.app.entity.ledger.JournalLine
import com.trading.app.entity.ledger.TransactionType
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
import java.time.LocalDate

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
    @PackageScope final AdvanceService advanceService

    CashPaymentService(CashPaymentRepository cashPaymentRepository, PartyRepository partyRepository, TransactionRepository transactionRepository, AdvanceBalanceCalculator advanceBalanceCalculator, InputValidator inputValidator, JournalService journalService, PartyLedgerAccountService partyLedgerAccountService, ChartOfAccountsSeeder chartOfAccountsSeeder, FinancialYearService financialYearService, AdvanceService advanceService) {
        this.cashPaymentRepository = cashPaymentRepository
        this.partyRepository = partyRepository
        this.transactionRepository = transactionRepository
        this.advanceBalanceCalculator = advanceBalanceCalculator
        this.inputValidator = inputValidator
        this.journalService = journalService
        this.partyLedgerAccountService = partyLedgerAccountService
        this.chartOfAccountsSeeder = chartOfAccountsSeeder
        this.financialYearService = financialYearService
        this.advanceService = advanceService
    }

    // Reject writes whose paymentDate falls in a closed financial year — mirrors the
    // guard enforced by ExpenseService/IncomeService/TransactionService.
    private void assertFyNotClosed(CashPayment payment) {
        if (payment.paymentDate == null) return
        String fy = financialYearService.calculateFinancialYear(payment.paymentDate)
        if (financialYearService.isClosed(fy)) {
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
        payment.firmId = currentUserId
        // An opening balance moves no money, so it has no account.
        if (payment.paymentMode != PaymentMode.OPENING) AccountService.requireMoneyAccount(payment.account, "Cash payment")
        inputValidator.validateAmount(payment.amount)
        assertFyNotClosed(payment)

        // Per-party max-transaction sanity cap (prevents ₹10 Cr / ₹10 L typos). null = no cap; 0 = zero cap.
        // Skip for opening balance mirror (that's a historical figure, not a new entry).
        if (payment.paymentMode != PaymentMode.OPENING &&
            !party.isWithinMaxTransactionAmount(payment.amount)) {
            throw new ValidationException(
                "Payment of ₹${payment.amount} exceeds the per-party cap for " +
                "'${party.name}' (₹${party.maxTransactionAmount}). " +
                "Raise the party's cap on the party edit page if this is intentional."
            )
        }

        // One running balance per party, as in real books: money first clears what is owed the
        // other way, only the rest becomes a new balance.
        //   RECEIVED: first settles advanceGiven (they owed us), rest → advanceReceived (we owe them)
        //   PAID:     first refunds advanceReceived (we owed them), rest → advanceGiven (they owe us)
        // Split decided on the balances *before* this payment; the journal mirrors the same split.
        boolean received = payment.type == PaymentType.RECEIVED
        BigDecimal opposite = (received ? party.advanceGiven : party.advanceReceived) ?: 0.0G
        BigDecimal settled = [payment.amount, opposite].min()
        BigDecimal fresh = payment.amount - settled
        if (received) {
            advanceBalanceCalculator.settleGiven(party, settled)
            advanceBalanceCalculator.recordReceived(party, fresh)
        } else {
            advanceBalanceCalculator.refundReceived(party, settled)
            advanceBalanceCalculator.recordGiven(party, fresh)
        }

        // Persist the updated party balance
        partyRepository.save(party)

        payment.party = party
        def saved = cashPaymentRepository.save(payment)
        postJournalForCashPayment(saved, settled, fresh)
        return saved
    }

    /**
     * NEW-J (owner-approved 2026-12-30): delete a cash payment and post a today-dated
     * journal reversal so the audit trail is preserved. Closed-FY lock refuses. After the
     * row is gone, replay the party's remaining cash payments + transactions to keep the
     * Party.advanceReceived / advanceGiven cache in sync with the journal.
     */
    @Transactional
    void deleteCashPayment(Long id) {
        def payment = cashPaymentRepository.findById(id)
            .orElseThrow { new InvalidTransactionException("Cash payment not found: ${id}") }
        String origFy = financialYearService.calculateFinancialYear(payment.paymentDate)
        if (financialYearService.isClosed(origFy)) {
            throw new ValidationException(
                "Cannot delete a cash payment from closed financial year ${origFy}."
            )
        }
        def party = payment.party ? partyRepository.findByIdForUpdate(payment.party.id).orElse(null) : null
        if (party != null) {
            assertAdvanceNotUsed(payment, party)
            takeBackFromParty(payment, party)
        }
        LocalDate today = LocalDate.now()
        journalService.reverseBySourceRef(
            "cashPayment:${id}" as String,
            today,
            financialYearService.calculateFinancialYear(today)
        )
        cashPaymentRepository.delete(payment)
        if (party != null) advanceService.netOffSides(party)
        refreshPartyAdvanceCache(party?.id)
    }

    // Money already set against a bill must come off the bill first, or the bill would stay paid by nothing.
    private void assertAdvanceNotUsed(CashPayment payment, Party party) {
        TransactionType usedOn = payment.type == PaymentType.RECEIVED ? TransactionType.SALE : TransactionType.PURCHASE
        def all = transactionRepository.findByPartyIdWithPayments(party.id), payments = cashPaymentRepository.findByPartyId(party.id)
        def bills = all.findAll { it.type == usedOn && it.paymentHistory.any { p -> p.paymentMode == PaymentMode.ADVANCE } }
        def uses = bills.collectMany { b -> b.paymentHistory.findAll { it.paymentMode == PaymentMode.ADVANCE } }
        def others = payments.findAll { it.id != payment.id && it.type == payment.type }
        boolean neededInAll = (uses.sum { it.amount } ?: 0.0G) > (others.sum { it.amount } ?: 0.0G)
        if (neededInAll || advanceBalanceCalculator.usedOnABill(payment, party, payments, all)) {
            throw new ValidationException(
                "This payment is already used as advance on ${bills.collect { it.invoiceNumber ?: '#' + it.id }.join(', ')}. " +
                "Delete the advance from the bill first, then delete this payment.")
        }
    }

    // Undo exactly the split this payment was booked with; its reversal voucher does the same in the ledger.
    private void takeBackFromParty(CashPayment payment, Party party) {
        def lines = journalService.journalEntryRepository.findBySourceRef("cashPayment:${payment.id}" as String).collectMany { it.lines }
        Closure<BigDecimal> booked = { boolean receivedSide ->
            Long accountId = partyLedgerAccountService.advanceBalanceAccount(party, receivedSide).id
            lines.findAll { it.account.id == accountId }.sum { it.credit - it.debit } ?: 0.0G
        }
        party.advanceReceived = (party.advanceReceived ?: 0.0G) - booked(true)
        party.advanceGiven    = (party.advanceGiven ?: 0.0G) + booked(false)
    }

    /** Replay remaining events to sync Party.advanceReceived / advanceGiven after a delete. */
    private void refreshPartyAdvanceCache(Long partyId) {
        if (partyId == null) return
        def party = partyRepository.findById(partyId).orElse(null)
        if (party == null) return
        def payments = cashPaymentRepository.findByPartyId(partyId)
        def transactions = transactionRepository.findByPartyIdWithPayments(partyId)
        advanceBalanceCalculator.refreshFromEvents(party, payments, transactions)
        partyRepository.save(party)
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
    // A party's two balances live in fixed journal accounts (PartyLedgerAccountService.advanceBalanceAccount):
    // a customer's old dues sit under Debtors, a supplier's under Creditors, true advances in the
    // advance accounts that AdvanceService consumes.
    //   RECEIVED: Dr <money side> / Cr given-account (settled) + Cr received-account (fresh)
    //   PAID:     Dr received-account (settled) + Dr given-account (fresh) / Cr <money side>
    // Money side is the bank/cash account; an OPENING balance moves no money, so its money side is
    // Opening Balance Equity in both directions.
    //
    // Errors propagate (no silent try/catch) — a journal post failure rolls back the
    // source save, surfacing dual-write bugs instead of hiding them.
    private void postJournalForCashPayment(CashPayment payment, BigDecimal settled, BigDecimal fresh) {
        chartOfAccountsSeeder.ensureSeededForCurrentTenant()
        BigDecimal amount = payment.amount
        boolean received = payment.type == PaymentType.RECEIVED
        boolean opening = payment.paymentMode == PaymentMode.OPENING

        def moneySide = opening ? requireSystemAccount("Opening Balance Equity") : payment.account
        if (moneySide == null) {
            throw new ValidationException(
                "Cash payment requires an account selection — balances cannot reconcile without it."
            )
        }

        Party party = payment.party
        def receivedAccount = partyLedgerAccountService.advanceBalanceAccount(party, true)
        def givenAccount    = partyLedgerAccountService.advanceBalanceAccount(party, false)
        List<JournalLine> lines = []
        if (received) {
            lines << journalService.debit(moneySide, amount)
            if (settled > 0) lines << journalService.credit(givenAccount, settled)
            if (fresh > 0)   lines << journalService.credit(receivedAccount, fresh)
        } else {
            if (settled > 0) lines << journalService.debit(receivedAccount, settled)
            if (fresh > 0)   lines << journalService.debit(givenAccount, fresh)
            lines << journalService.credit(moneySide, amount)
        }
        VoucherType voucherType = opening ? VoucherType.JOURNAL
            : (received ? VoucherType.RECEIPT : VoucherType.PAYMENT)

        journalService.post(
            voucherType,
            payment.paymentDate,
            payment.description ?: "${payment.paymentMode.name()} ${payment.type.name().toLowerCase()} — ${party.name}",
            lines,
            null,
            "cashPayment:${payment.id}" as String,
            null
        )
    }

    private com.trading.app.entity.account.Account requireSystemAccount(String name) {
        def account = partyLedgerAccountService.accountRepository.findFirstByIsSystemTrueAndAccountHolderName(name)
        if (account == null) {
            throw new ValidationException(
                "Chart of accounts not seeded: '${name}' missing. Restart app to run ChartOfAccountsSeeder."
            )
        }
        return account
    }


}
