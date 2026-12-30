package com.trading.app.service

import com.trading.app.entity.account.Account
import com.trading.app.entity.party.Party
import com.trading.app.entity.party.PartyType
import com.trading.app.exception.ValidationException
import com.trading.app.repository.AccountRepository
import com.trading.app.security.TenantContext
import groovy.transform.PackageScope
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * Resolves a Party to its personal ledger account, creating one lazily on first use.
 *
 * In classical double-entry each debtor / creditor has a dedicated sub-account under
 * the Debtors or Creditors control account; this is how Tally and Zoho model party
 * balances. We adopt the same model here so JournalService can post Dr/Cr against a
 * party.
 *
 * Parent control account is chosen from party.type:
 *   BUYER / BOTH / PROPRIETOR → Debtors (Receivables)
 *   SUPPLIER                  → Creditors (Payables)
 *
 * A party sub-account can swing both ways (debit = they owe us, credit = we owe them);
 * the parent is just the default classification. Balance Sheet reports re-classify any
 * sub-account whose balance opposes its parent at read-time.
 *
 * ponytail: lazy creation on first journal post, not up-front seeding per party.
 * Keeps the Account table small for firms with hundreds of inactive parties.
 */
@Service
class PartyLedgerAccountService {

    @PackageScope final AccountRepository accountRepository
    @PackageScope final ChartOfAccountsSeeder chartOfAccountsSeeder

    PartyLedgerAccountService(AccountRepository accountRepository,
                              ChartOfAccountsSeeder chartOfAccountsSeeder) {
        this.accountRepository = accountRepository
        this.chartOfAccountsSeeder = chartOfAccountsSeeder
    }

    /**
     * Return the Account that represents `party` in the ledger, creating it if needed.
     *
     * @throws ValidationException if the chart of accounts hasn't been seeded for this
     *   tenant yet (parent control account missing — ChartOfAccountsSeeder didn't run).
     */
    @Transactional
    Account getOrCreateForParty(Party party) {
        if (party == null) throw new IllegalArgumentException("party is required")
        Long tenantId = TenantContext.getUserId()
        if (tenantId == null || tenantId == -1L) {
            throw new IllegalStateException("No tenant context for party ledger lookup")
        }

        // Auto-seed chart on first use — covers tests and legacy firms.
        chartOfAccountsSeeder.ensureSeededForCurrentTenant()

        // Already linked? (indexed lookup, tenant-filtered)
        def existing = accountRepository.findFirstByPartyId(party.id)
        if (existing != null) return existing

        // Determine parent control account from party.type
        String parentName = (party.type == PartyType.SUPPLIER)
            ? "Creditors (Payables)"
            : "Debtors (Receivables)"
        def parent = accountRepository.findFirstByIsSystemTrueAndAccountHolderName(parentName)
        if (parent == null) {
            throw new ValidationException(
                "Chart of accounts not seeded: '${parentName}' control account missing. " +
                "Restart the app to trigger ChartOfAccountsSeeder, or run it manually."
            )
        }

        def leaf = new Account(
            ownerUserId:        tenantId,
            accountHolderName:  party.name,
            type:               null,                // chart row, not a user-pickable account
            category:           parent.category,     // inherit from control (ASSET or LIABILITY)
            isSystem:           false,
            parentAccountId:    parent.id,
            partyId:            party.id,
            openingBalance:     0.0G,
            active:             true
        )
        return accountRepository.save(leaf)
    }

    /**
     * Journal account that holds a party's advanceReceived (receivedSide = true: we owe them) or
     * advanceGiven (false: they owe us) balance. The one rule for cash payments, opening balances,
     * advance application and backfill:
     *   advanceReceived → SUPPLIER: its own ledger (a payable)    · BUYER/BOTH/PROPRIETOR: Customer Advances
     *   advanceGiven    → BUYER:    its own ledger (a receivable) · SUPPLIER/BOTH/PROPRIETOR: Supplier Advances
     * Advance accounts hold only balances a sale (BUYER/BOTH) or purchase (SUPPLIER/BOTH) can consume.
     */
    Account advanceBalanceAccount(Party party, boolean receivedSide) {
        if (receivedSide && party.type == PartyType.SUPPLIER) return getOrCreateForParty(party)
        if (!receivedSide && party.type == PartyType.BUYER) return getOrCreateForParty(party)
        String name = receivedSide ? "Customer Advances" : "Supplier Advances"
        Account account = accountRepository.findFirstByIsSystemTrueAndAccountHolderName(name)
        if (account == null) {
            throw new ValidationException("Chart of accounts not seeded: '${name}' missing. Restart app to run ChartOfAccountsSeeder.")
        }
        return account
    }
}
