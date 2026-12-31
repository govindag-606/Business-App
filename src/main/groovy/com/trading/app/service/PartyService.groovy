package com.trading.app.service
import groovy.transform.PackageScope
import com.trading.app.exception.InvalidPartyException

import com.trading.app.exception.ValidationException
import com.trading.app.entity.ledger.CashPayment
import com.trading.app.entity.party.Party
import com.trading.app.entity.party.PartyCategory
import com.trading.app.entity.ledger.PaymentType
import com.trading.app.entity.ledger.PaymentMode
import com.trading.app.dto.PartyDTO
import com.trading.app.repository.CashPaymentRepository
import com.trading.app.repository.PartyRepository
import com.trading.app.security.TenantContext
import com.trading.app.util.InputValidator
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate

@Service
class PartyService {

    @PackageScope final PartyRepository partyRepository
    @PackageScope final CashPaymentRepository cashPaymentRepository
    @PackageScope final CashPaymentService cashPaymentService
    @PackageScope final FirmSettingsService firmSettingsService
    @PackageScope final InputValidator inputValidator
    @PackageScope final PartyBalanceService balanceService

    PartyService(PartyRepository partyRepository, CashPaymentRepository cashPaymentRepository, CashPaymentService cashPaymentService, FirmSettingsService firmSettingsService, InputValidator inputValidator, PartyBalanceService balanceService) {
        this.partyRepository = partyRepository
        this.cashPaymentRepository = cashPaymentRepository
        this.cashPaymentService = cashPaymentService
        this.firmSettingsService = firmSettingsService
        this.inputValidator = inputValidator
        this.balanceService = balanceService
    }

    // ─── CRUD ────────────────────────────────────────────────────────────────

    /**
     * Create a new party with optional opening balance.
     * Atomically creates the party, opening advance payment, and recalculates balance.
     * All operations roll back together on any failure.
     */
    @Transactional
    PartyDTO createParty(Party party) {
        // Set tenant ID from current security context
        Long currentUserId = TenantContext.getUserId()
        if (currentUserId == null || currentUserId == -1L) {
            throw new IllegalStateException("No tenant context available for party creation")
        }
        party.ownerUserId = currentUserId

        if (party.type == com.trading.app.entity.party.PartyType.PROPRIETOR) {
            throw new ValidationException("Cannot create a PROPRIETOR party manually. The proprietor is auto-created from firm settings.")
        }

        inputValidator.validateParty(party)
        BigDecimal openingBal = party.openingBalance ?: 0.0
        LocalDate openingDate = party.openingBalanceDate
        if (openingDate && openingDate.isAfter(LocalDate.now())) {
            throw new ValidationException("Opening balance date cannot be in the future")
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
        def party = partyRepository.findById(id).orElseThrow { new InvalidPartyException("Party not found: $id") }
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
            .orElseThrow { new InvalidPartyException("Party not found: $id") }
    }

    @Transactional(readOnly = true)
    List<PartyDTO> getAllParties() {
        def parties = partyRepository.findAll().findAll { !it.isWalkIn }
        return parties.collect { new PartyDTO(it) }
    }

    /**
     * The firm's internal "Walk-in Customer" party — target FK for walk-in transactions.
     * Auto-seeded on firm creation (AdminUserController) and for existing firms by V9. Callers
     * that pass through this method don't need to know whether the current tenant uses the
     * walk-in flow: the party is always present for an active firm.
     */
    @Transactional(readOnly = true)
    Party getWalkInParty() {
        return partyRepository.findFirstByIsWalkInTrue()
            .orElseThrow { new IllegalStateException("Walk-in party not seeded for this firm") }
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
        def parties = partyRepository.findAll().findAll { !it.isWalkIn }
        parties.each { party ->
            balanceService.recalculatePartyBalance(party.id)
        }
        return parties.collect { new PartyDTO(it) }
    }

    /**
     * Update party details. Does not allow opening balance modification.
     * All updates are atomic within a single transaction.
     */
    @Transactional
    PartyDTO updateParty(Long id, Party details) {
        // Set tenant ID from current security context
        Long currentUserId = TenantContext.getUserId()
        if (currentUserId == null || currentUserId == -1L) {
            throw new IllegalStateException("No tenant context available for party update")
        }
        // Pessimistic lock to prevent concurrent modifications
        def party = partyRepository.findByIdForUpdate(id)
            .orElseThrow { new InvalidPartyException("Party not found: $id") }

        // CRITICAL: Opening balance is immutable after party creation
        // If form contains a different opening balance, reject the update
        if (details.openingBalance != null && details.openingBalance != 0.0) {
            throw new ValidationException(
                "Cannot modify opening balance for party '${party.name}'. " +
                "Opening balance is immutable after party creation. " +
                "To change historical balance, delete and recreate the party."
            )
        }

        // PROPRIETOR is a special singleton — its type is immutable, and no other party may become PROPRIETOR
        if (party.type == com.trading.app.entity.party.PartyType.PROPRIETOR && details.type != com.trading.app.entity.party.PartyType.PROPRIETOR) {
            throw new ValidationException("Cannot change type of the proprietor party.")
        }
        if (party.type != com.trading.app.entity.party.PartyType.PROPRIETOR && details.type == com.trading.app.entity.party.PartyType.PROPRIETOR) {
            throw new ValidationException("Cannot promote an existing party to PROPRIETOR. The proprietor is auto-created from firm settings.")
        }
        assertTypeChangeKeepsBalanceAccounts(party, details.type)

        party.name                 = details.name
        party.contactPerson        = details.contactPerson
        party.phone                = details.phone
        party.address              = details.address
        party.type                 = details.type
        party.category             = details.category ?: PartyCategory.INDIVIDUAL
        party.gstNumber            = details.gstNumber
        party.maxTransactionAmount = details.maxTransactionAmount   // NULL = no cap; 0 = literal zero; X = cap
        // Preserve existing opening balance (never allow modification)
        party.lastUpdated          = new Date()

        partyRepository.save(party)
        recalculatePartyBalance(id)
        return getById(id)
    }

    // ─── BALANCE ─────────────────────────────────────────────────────────────

    BigDecimal getAdvanceBalance(Long partyId) {
        partyRepository.findById(partyId).map { it.advanceBalance ?: 0.0G }.orElse(0.0G)
    }

    @Transactional
    void recalculatePartyBalance(Long partyId) {
        balanceService.recalculatePartyBalance(partyId)
    }

    // ─── SUMMARY & LEDGER ────────────────────────────────────────────────────

    Map calculateNetPosition(Long partyId) {
        def party = getById(partyId)
        return balanceService.calculateNetPosition(partyId, party)
    }

    Map getPartySummary(Long partyId) {
        def party = getById(partyId)
        return balanceService.getPartySummary(partyId, party)
    }

    @Transactional(readOnly = true)
    Map getPartyLedger(Long partyId) {
        def ledger = balanceService.getPartyLedger(partyId)
        def party = getById(partyId)
        return [party: party, entries: ledger.entries, summary: ledger.summary]
    }

    boolean hasOpeningBalance(Long partyId) {
        balanceService.hasOpeningBalance(partyId)
    }

    BigDecimal getOpeningBalance(Long partyId) {
        balanceService.getOpeningBalance(partyId)
    }

    // ─── HELPERS ─────────────────────────────────────────────────────────────

    // A party's balances sit in journal accounts chosen by its type (PartyLedgerAccountService.
    // advanceBalanceAccount), and a used advance can come back later (payment deleted). Changing the
    // type would leave those amounts in the wrong account, so it is allowed only before any history.
    private void assertTypeChangeKeepsBalanceAccounts(Party party, com.trading.app.entity.party.PartyType newType) {
        if (newType == null || newType == party.type) return
        boolean hasHistory = !cashPaymentRepository.findByPartyId(party.id).isEmpty() ||
            !balanceService.transactionRepository.findByPartyId(party.id).isEmpty()
        if (hasHistory) {
            throw new ValidationException(
                "Cannot change '${party.name}' from ${party.type} to ${newType}: it already has transactions or " +
                "cash payments (incl. an opening balance). Create a new party with the right type instead.")
        }
    }

    private void createOpeningAdvance(Party party, BigDecimal openingBal, LocalDate openingDate = null) {
        LocalDate effectiveDate = openingDate ?: LocalDate.now()
        def payment = new CashPayment(
            party       : party,
            type        : openingBal > 0 ? PaymentType.RECEIVED : PaymentType.PAID,
            amount      : openingBal.abs(),
            paymentMode : PaymentMode.OPENING,
            description : "Opening Balance",
            paymentDate : effectiveDate,
            account     : null,
            remarks     : "Pre-app opening balance"
        )
        cashPaymentService.createCashPaymentWithAdvanceUpdate(payment, party)
    }

    Map getAdvanceSummary(Long partyId, String transactionType = null) {
        return balanceService.getAdvanceSummary(partyId, transactionType)
    }
}
