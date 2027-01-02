package com.trading.app.service
import groovy.transform.PackageScope

import com.trading.app.entity.FirmSettings
import com.trading.app.entity.party.Party
import com.trading.app.entity.party.PartyCategory
import com.trading.app.entity.party.PartyType
import com.trading.app.exception.ValidationException
import com.trading.app.repository.AccountRepository
import com.trading.app.repository.FirmRepository
import com.trading.app.repository.FirmSettingsRepository
import com.trading.app.repository.PartyRepository
import com.trading.app.repository.UserRepository
import com.trading.app.security.TenantContext
import jakarta.validation.Validator
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate

@Service
@Transactional
class FirmSettingsService {

    @PackageScope final FirmSettingsRepository firmSettingsRepository
    @PackageScope final UserRepository userRepository
    @PackageScope final FirmRepository firmRepository
    @PackageScope final AccountRepository accountRepository
    @PackageScope final PartyRepository partyRepository
    @PackageScope final Validator validator

    FirmSettingsService(FirmSettingsRepository firmSettingsRepository, UserRepository userRepository, FirmRepository firmRepository, AccountRepository accountRepository, PartyRepository partyRepository, Validator validator) {
        this.firmSettingsRepository = firmSettingsRepository
        this.userRepository = userRepository
        this.firmRepository = firmRepository
        this.accountRepository = accountRepository
        this.partyRepository = partyRepository
        this.validator = validator
    }

    // Tenant-scoped: Hibernate @TenantId restricts findAll() to the current firm's row.
    // Returns an in-memory default seeded from the firm's canonical name (firm.name).
    FirmSettings getSettings() {
        def rows = firmSettingsRepository.findAll()
        if (!rows.isEmpty()) return rows.first()
        Long firmId = TenantContext.getUserId()
        def firm = (firmId != null && firmId != -1L) ? firmRepository.findById(firmId).orElse(null) : null
        return new FirmSettings(
            firmName           : firm?.name,
            ownerName          : "Owner",
            financialYearStart : com.trading.app.util.FinancialYears.startOf(LocalDate.now())
        )
    }

    FirmSettings saveSettings(FirmSettings settings) {
        // Validate FirmSettings before saving (overdueThresholdDays, etc.)
        def violations = validator.validate(settings)
        if (!violations.isEmpty()) {
            String messages = violations.collect { "${it.propertyPath}: ${it.message}" }.join("; ")
            throw new ValidationException("Invalid FirmSettings: $messages")
        }

        // defaultBankAccountId isn't a DB FK (plain Long column) — enforce referential integrity here.
        if (settings.defaultBankAccountId != null) {
            def acct = accountRepository.findById(settings.defaultBankAccountId).orElse(null)
            if (acct == null) {
                throw new ValidationException("Default bank account not found (id=${settings.defaultBankAccountId})")
            }
            if (acct.active == false) {
                throw new ValidationException("Default bank account '${acct.accountHolderName}' is deactivated")
            }
            if (acct.type != com.trading.app.entity.account.AccountType.BANK) {
                throw new ValidationException("Default bank account must be of type BANK (got ${acct.type})")
            }
        }

        def existing = firmSettingsRepository.findAll()
        if (!existing.isEmpty()) {
            settings.id = existing.first().id
        }
        settings.lastUpdated = new Date()
        def saved = firmSettingsRepository.save(settings)
        ensureProprietorParty(saved)
        return saved
    }

    /**
     * Ensure one PROPRIETOR party exists for this tenant.
     * Name = settings.ownerName (fallback: "Proprietor"). Idempotent.
     *
     * ponytail: in-JVM mutex per tenant guards against the double-submit race (two tabs
     * posting Settings concurrently both see "no proprietor" and both insert). Single-instance
     * deployment makes this sufficient; upgrade path = a partial unique index
     * `(firm_id) WHERE type = 'PROPRIETOR'` once H2 supports it or we move to Postgres.
     */
    private void ensureProprietorParty(FirmSettings settings) {
        Long tenantId = settings.firmId ?: TenantContext.getUserId()
        if (tenantId == com.trading.app.security.CurrentTenantResolver.NO_TENANT_SENTINEL) return   // the admin's backup schedule, not a firm
        String lockKey = ("proprietor-party-" + tenantId).intern()
        synchronized (lockKey) {
            def existing = partyRepository.findAll().find { it.type == PartyType.PROPRIETOR }
            if (existing != null) return

            String name = (settings.ownerName?.trim() ?: "Proprietor")
            // Avoid collision with uk_party_owner_name — if someone already took the name, suffix
            if (partyRepository.findAll().any { it.name == name }) {
                name = "${name} (Owner)"
            }
            def proprietor = new Party(
                name    : name,
                type    : PartyType.PROPRIETOR,
                category: PartyCategory.INDIVIDUAL
            )
            partyRepository.save(proprietor)
        }
    }
}
