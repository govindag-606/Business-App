package com.trading.app.service

import com.trading.app.entity.CashPayment
import com.trading.app.entity.Party
import com.trading.app.entity.PaymentType
import com.trading.app.entity.PaymentMode
import com.trading.app.entity.TransactionType
import com.trading.app.dto.PartyDTO
import com.trading.app.repository.CashPaymentRepository
import com.trading.app.repository.PartyRepository
import com.trading.app.repository.TransactionRepository
import com.trading.app.util.AdvanceBalanceCalculator
import com.trading.app.util.BalanceCalculator
import com.trading.app.util.PaymentAggregator
import com.trading.app.util.InputValidator
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate

@Service
class PartyService {

    @Autowired PartyRepository       partyRepository
    @Autowired TransactionRepository transactionRepository
    @Autowired CashPaymentRepository cashPaymentRepository
    @Autowired CashPaymentService    cashPaymentService
    @Autowired FirmSettingsService   firmSettingsService
    @Autowired BalanceCalculator     balanceCalculator
    @Autowired AdvanceBalanceCalculator advanceBalanceCalculator
    @Autowired PaymentAggregator     paymentAggregator
    @Autowired InputValidator        inputValidator

    // ─── CRUD ────────────────────────────────────────────────────────────────

    /**
     * Create a new party with optional opening balance.
     * Atomically creates the party, opening advance payment, and recalculates balance.
     * All operations roll back together on any failure.
     */
    @Transactional
    PartyDTO createParty(Party party) {
        inputValidator.validateParty(party)
        BigDecimal openingBal = party.openingBalance ?: 0.0
        LocalDate openingDate = party.openingBalanceDate
        if (openingDate && openingDate.isAfter(LocalDate.now())) {
            throw new RuntimeException("Opening balance date cannot be in the future")
        }
        party.openingBalance = 0.0     // never persist on Party — lives as a CashPayment
        def saved = partyRepository.save(party)

        if (openingBal != 0.0)
            createOpeningAdvance(saved, openingBal, openingDate)

        recalculatePartyBalance(saved.id)
        return getById(saved.id)
    }

    @Transactional(readOnly = true)
    PartyDTO getById(Long id) {
        def party = partyRepository.findById(id).orElseThrow { new RuntimeException("Party not found: $id") }
        return new PartyDTO(party)
    }

    /**
     * Return the managed Party entity for use by controllers/services that need
     * the entity (not the DTO) — e.g. constructing a Transaction. Caller is
     * responsible for the surrounding transaction boundary.
     */
    @Transactional(readOnly = true)
    Party getEntityById(Long id) {
        return partyRepository.findById(id)
            .orElseThrow { new RuntimeException("Party not found: $id") }
    }

    @Transactional(readOnly = true)
    List<PartyDTO> getAllParties() {
        def parties = partyRepository.findAll()
        return parties.collect { new PartyDTO(it) }
    }

    /**
     * Like getAllParties() but recomputes each party's currentBalance from its current
     * transactions before returning. Use this for listing pages (/parties, dashboard)
     * where the displayed balance must match what /transactions shows. The cached
     * party.currentBalance field can drift if any prior write path didn't recalc
     * (or wrote in a buggy state); this method makes that drift invisible to readers.
     * Cheap form-dropdown callers should keep using getAllParties().
     */
    @Transactional
    List<PartyDTO> getAllPartiesWithRefreshedBalances() {
        def parties = partyRepository.findAll()
        parties.each { party ->
            def txns = transactionRepository.findByPartyId(party.id)
            balanceCalculator.recalculatePartyBalance(party, txns)
        }
        partyRepository.saveAll(parties)
        return parties.collect { new PartyDTO(it) }
    }

    /**
     * Update party details. Does not allow opening balance modification.
     * All updates are atomic within a single transaction.
     */
    @Transactional
    PartyDTO updateParty(Long id, Party details) {
        // Pessimistic lock to prevent concurrent modifications
        def party = partyRepository.findByIdForUpdate(id)
            .orElseThrow { new RuntimeException("Party not found: $id") }

        // CRITICAL: Opening balance is immutable after party creation
        // If form contains a different opening balance, reject the update
        if (details.openingBalance != null && details.openingBalance != 0.0) {
            throw new RuntimeException(
                "Cannot modify opening balance for party '${party.name}'. " +
                "Opening balance is immutable after party creation. " +
                "To change historical balance, delete and recreate the party."
            )
        }

        party.name           = details.name
        party.contactPerson  = details.contactPerson
        party.phone          = details.phone
        party.address        = details.address
        party.type           = details.type
        // Preserve existing opening balance (never allow modification)
        party.lastUpdated    = new Date()

        partyRepository.save(party)
        recalculatePartyBalance(id)
        return getById(id)
    }

    /**
     * Delete a party only if no transactions and no cash payments reference it.
     * Prevents orphaned transaction records and ensures clean data integrity.
     * @param id Party ID to delete
     * @throws RuntimeException if transactions or payments exist for this party
     */
    @Transactional
    void deleteParty(Long id) {
        def party = getById(id)  // Verify party exists first

        // Check for any transactions using this party
        def existingTransactions = transactionRepository.findByPartyId(id)
        if (!existingTransactions.empty) {
            throw new RuntimeException(
                "Cannot delete party '${party.name}': ${existingTransactions.size()} transaction(s) reference it. " +
                "Delete or reassign those transactions first."
            )
        }

        // Check for any cash payments using this party
        def existingPayments = cashPaymentRepository.findByPartyId(id)
        if (!existingPayments.empty) {
            throw new RuntimeException(
                "Cannot delete party '${party.name}': ${existingPayments.size()} cash payment(s) reference it. " +
                "Delete or reassign those payments first."
            )
        }

        // Safe to delete
        partyRepository.deleteById(id)
    }

    // ─── BALANCE ─────────────────────────────────────────────────────────────

    BigDecimal getAdvanceBalance(Long partyId) {
        // Net signed balance via the back-compat getter (advanceReceived - advanceGiven).
        partyRepository.findById(partyId).map { it.advanceBalance ?: 0.0G }.orElse(0.0G)
    }

    /**
     * Recalculate party balance from all transactions and payments.
     * Reads all transaction history and atomically updates balance in one transaction.
     * CRITICAL: Includes opening balance in final calculation (opening is stored as CashPayment).
     * CRITICAL: Uses pessimistic write lock to prevent concurrent balance corruption.
     */
    @Transactional
    void recalculatePartyBalance(Long partyId) {
        // Pessimistic lock to prevent concurrent updates while recalculating
        def party = partyRepository.findByIdForUpdate(partyId)
            .orElseThrow { new RuntimeException("Party not found: $partyId") }
        // Use findByPartyId (no JOIN FETCH) — BalanceCalculator only reads
        // it.type and it.dueAmount (scalar fields). LEFT JOIN FETCH on the
        // paymentHistory bag would double-populate the collection of a
        // just-mutated transaction in the same session, breaking @PreUpdate.
        def transactions = transactionRepository.findByPartyId(partyId)
        balanceCalculator.recalculatePartyBalance(party, transactions)

        // CRITICAL: Add opening balance to currentBalance (opening is stored as CashPayment)
        BigDecimal openingBal = readOpeningCashPaymentAmount(partyId)
        party.currentBalance = (party.currentBalance ?: 0.0) + openingBal

        partyRepository.save(party)
    }

    // ─── SUMMARY & LEDGER ────────────────────────────────────────────────────

    Map calculateNetPosition(Long partyId) {
        def party = getById(partyId)
        def transactions = transactionRepository.findByPartyIdAndTransactionDateBetweenWithPayments(
            partyId, LocalDate.now().minusDays(30).atStartOfDay(), LocalDate.now().atTime(23, 59, 59)
        )
        return balanceCalculator.calculateNetPosition(party, transactions)
    }

    Map getPartySummary(Long partyId) {
        def party = getById(partyId)
        def transactions = transactionRepository.findByPartyId(party.id)

        // Opening contribution is bundled into advanceReceived/advanceGiven via the opening CashPayment.
        // Surfaced separately for informational display only (does not feed into netPosition).
        BigDecimal openingForDisplay = readOpeningCashPaymentAmount(party.id)

        BigDecimal advanceReceived = party.advanceReceived ?: 0.0G
        BigDecimal advanceGiven    = party.advanceGiven    ?: 0.0G
        BigDecimal netAdvance      = advanceReceived - advanceGiven

        if (transactions.empty) {
            BigDecimal netPos = -netAdvance  // +adv = they paid us → we owe them goods
            return [
                party: party, lastTransactionDate: null,
                totalSales: 0, totalPurchases: 0, salesDue: 0, purchaseDue: 0,
                advanceGiven   : advanceGiven,
                advanceReceived: advanceReceived,
                openingBalance : openingForDisplay,
                finalPayable   : netPos < 0 ? netPos.abs() : 0.0G,
                finalReceivable: netPos > 0 ? netPos : 0.0G,
                isSettled      : netAdvance == 0.0G
            ]
        }

        BigDecimal totalSales     = transactions.findAll { it.type == TransactionType.SALE     }.sum { it.amount }     ?: 0.0G
        BigDecimal totalPurchases = transactions.findAll { it.type == TransactionType.PURCHASE }.sum { it.amount }     ?: 0.0G
        BigDecimal salesPaid      = transactions.findAll { it.type == TransactionType.SALE     }.sum { it.paidAmount } ?: 0.0G
        BigDecimal purchasePaid   = transactions.findAll { it.type == TransactionType.PURCHASE }.sum { it.paidAmount } ?: 0.0G

        BigDecimal salesDue       = totalSales - salesPaid
        BigDecimal purchaseDue    = totalPurchases - purchasePaid

        BigDecimal netPosition = salesDue - purchaseDue - netAdvance

        return [
            party              : party,
            lastTransactionDate: transactions.sort { it.transactionDate }.last()?.transactionDate,
            totalSales         : totalSales,
            totalPurchases     : totalPurchases,
            salesDue           : salesDue,
            purchaseDue        : purchaseDue,
            advanceGiven       : advanceGiven,
            advanceReceived    : advanceReceived,
            openingBalance     : openingForDisplay,
            finalPayable       : netPosition < 0 ? netPosition.abs() : 0.0,
            finalReceivable    : netPosition > 0 ? netPosition       : 0.0,
            isSettled          : netPosition == 0.0
        ]
    }

    @Transactional(readOnly = true)
    Map getPartyLedger(Long partyId) {
        def party        = getById(partyId)
        def transactions = transactionRepository.findByPartyId(partyId)
        def cashPayments = cashPaymentRepository.findByPartyIdAndPaymentDateBetween(
            partyId, LocalDate.of(2000, 1, 1), LocalDate.now()
        )

        def entries = []

        // Cash payment entries — opening uses paymentMode="OPENING" purely as a display tag.
        // The PaymentType (RECEIVED / PAID) determines the debit / credit column.
        cashPayments.each { p ->
            boolean isOpening = (p.paymentMode == PaymentMode.OPENING)
            String label = isOpening ? "Opening Balance"
                         : p.type.toString() == 'PAID' ? 'Cash Paid'
                         : 'Cash Received'
            entries << [
                date       : p.paymentDate,
                description: label,
                debit      : p.type.toString() == "PAID"     ? p.amount : 0.0,
                credit     : p.type.toString() == "RECEIVED" ? p.amount : 0.0,
                isOpening  : isOpening
            ]
        }

        // Transaction entries + payment sub-entries
        transactions.each { txn ->
            entries << [
                date       : txn.transactionDate,
                description: "${txn.type} – ${txn.product.name}",
                debit      : txn.type == TransactionType.SALE     ? txn.amount : 0.0,
                credit     : txn.type == TransactionType.PURCHASE ? txn.amount : 0.0,
                isOpening  : false
            ]

            txn.paymentHistory?.each { p ->
                boolean isAdvance = p.paymentMode == PaymentMode.ADVANCE
                BigDecimal pDebit  = 0.0
                BigDecimal pCredit = 0.0

                if (isAdvance) {
                    // Advance adjustment — opposite direction to the transaction
                    if (txn.type == TransactionType.PURCHASE) pCredit = p.amount
                    else                        pDebit  = p.amount
                } else {
                    // Cash payment
                    if (txn.type == TransactionType.PURCHASE) pDebit  = p.amount
                    else                        pCredit = p.amount
                }

                entries << [
                    date       : p.paymentDate,
                    description: p.remarks ?: "Payment",
                    debit      : pDebit,
                    credit     : pCredit,
                    isOpening  : false
                ]
            }
        }

        entries = entries.sort { it.date instanceof java.time.LocalDateTime ? it.date.toLocalDate() : it.date }

        BigDecimal balance = 0.0
        entries.each { e ->
            balance += (e.debit  ?: 0.0)
            balance -= (e.credit ?: 0.0)
            e.balance = balance
        }

        return [party: party, entries: entries]
    }

    // True if this party already has an opening-balance entry — used by the UI to lock the field.
    boolean hasOpeningBalance(Long partyId) {
        cashPaymentRepository.findByPartyId(partyId).any { it.paymentMode == PaymentMode.OPENING }
    }

    // ─── HELPERS ─────────────────────────────────────────────────────────────

    // Returns the signed display value: + means they paid us advance (positive openingBalance input),
    // − means we paid them advance. Reads the first OPENING CashPayment for the party.
    private BigDecimal readOpeningCashPaymentAmount(Long partyId) {
        def payment = cashPaymentRepository.findByPartyId(partyId)
            .find { it.paymentMode == PaymentMode.OPENING }
        if (!payment) return 0.0
        return payment.type == PaymentType.RECEIVED ? payment.amount : -payment.amount
    }

    // Records the opening purely as an advance — no Account linkage. A bank/cash account
    // tracks live cash on hand; an opening balance is a pre-app advance position, not a
    // current cash movement, so it must not bump any account balance.
    // IMPORTANT: PartyService owns the party mutation; CashPaymentService just creates the payment record.
    private void createOpeningAdvance(Party party, BigDecimal openingBal, LocalDate openingDate = null) {
        LocalDate effectiveDate = openingDate ?:
            (firmSettingsService.getSettings().financialYearStart ?: LocalDate.now())
        def payment = new CashPayment(
            party       : party,
            type        : openingBal > 0 ? PaymentType.RECEIVED : PaymentType.PAID,
            amount      : openingBal.abs(),
            paymentMode : PaymentMode.OPENING,                        // display tag only
            description : "Opening Balance",
            paymentDate : effectiveDate,
            account     : null,                                       // intentionally not tied to a cash/bank account
            remarks     : "Pre-app opening balance"
        )
        // Use the version that also updates party's advance balance
        // PartyService owns this mutation; CashPaymentService just records payment
        cashPaymentService.createCashPaymentWithAdvanceUpdate(payment, party)
    }

    /**
     * Get comprehensive advance summary for a party.
     * Separates opening balance (historical, immutable) from live transaction advances (current).
     * Optionally calculates usable advance for a specific transaction type.
     *
     * @param partyId Party ID
     * @param transactionType Optional transaction type ("SALE" or "PURCHASE") for usable advance calculation
     * @return Map with opening balance, live advance, total position, and usable advance
     */
    Map getAdvanceSummary(Long partyId, String transactionType = null) {
        def party = getById(partyId)

        // Read opening balance from the OPENING CashPayment (signed value)
        BigDecimal openingBalance = readOpeningCashPaymentAmount(partyId)

        // Calculate live advance: total minus opening (net signed = received - given)
        BigDecimal totalAdvancePosition = party.advanceBalance ?: 0.0G
        BigDecimal liveAdvance = totalAdvancePosition - openingBalance

        // Calculate usable advance for specific transaction type (if provided)
        BigDecimal usableAdvance = 0.0
        if (transactionType) {
            usableAdvance = advanceBalanceCalculator.calculateUsableAdvance(party, transactionType)
        }

        return [
            party                  : party,
            openingBalance         : openingBalance,           // Historical (immutable)
            liveAdvance            : liveAdvance,              // Current advances applied
            totalAdvancePosition   : totalAdvancePosition,     // Sum of opening + live
            usableAdvance          : usableAdvance,            // Available for new txn (if transactionType provided)
            summary                : [
                "Opening Balance"   : openingBalance,
                "Live Advances"     : liveAdvance,
                "Total Position"    : totalAdvancePosition,
                "Available for New" : usableAdvance
            ]
        ]
    }

    /**
     * Get party status including limit compliance.
     *
     * @param partyId Party ID
     * @return Map with party, advance status (current, limit, headroom, percent used), and credit status
     */
    Map getPartyLimitStatus(Long partyId) {
        def party = getById(partyId)

        return [
            party: party,
            advanceStatus: [
                current: party.advanceReceived ?: 0.0G,
                limit: party.advanceLimit,
                headroom: party.advanceHeadroom,
                percentUsed: party.advanceLimit > 0 ?
                    (party.advanceReceived ?: 0.0G).divide(party.advanceLimit, 6, BigDecimal.ROUND_HALF_UP).multiply(100G).setScale(1, BigDecimal.ROUND_HALF_UP) : 0
            ],
            creditStatus: [
                current: party.currentBalance > 0 ? party.currentBalance : 0,
                limit: party.creditLimit,
                headroom: party.creditHeadroom,
                percentUsed: party.creditLimit > 0 ?
                    party.currentBalance.divide(party.creditLimit, 6, BigDecimal.ROUND_HALF_UP).multiply(100G).setScale(1, BigDecimal.ROUND_HALF_UP) : 0
            ]
        ]
    }
}
