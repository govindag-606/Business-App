package com.trading.app.service
import groovy.transform.PackageScope

import com.trading.app.entity.FirmSettings
import com.trading.app.exception.ValidationException
import com.trading.app.repository.AccountRepository
import com.trading.app.repository.FirmSettingsRepository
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
    @PackageScope final AccountRepository accountRepository
    @PackageScope final Validator validator

    FirmSettingsService(FirmSettingsRepository firmSettingsRepository, UserRepository userRepository, AccountRepository accountRepository, Validator validator) {
        this.firmSettingsRepository = firmSettingsRepository
        this.userRepository = userRepository
        this.accountRepository = accountRepository
        this.validator = validator
    }

    // Tenant-scoped: Hibernate @TenantId restricts findAll() to the current firm's row.
    // Returns an in-memory default seeded from the firm name the admin entered at user creation.
    // firmName is @NotBlank in UserForm, so user?.firmName is guaranteed non-null for FIRM users.
    FirmSettings getSettings() {
        def rows = firmSettingsRepository.findAll()
        if (!rows.isEmpty()) return rows.first()
        Long userId = TenantContext.getUserId()
        def user = (userId != null && userId != -1L) ? userRepository.findById(userId).orElse(null) : null
        return new FirmSettings(
            firmName           : user?.firmName,
            ownerName          : "Owner",
            financialYearStart : LocalDate.now().withMonth(4).withDayOfMonth(1)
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
        firmSettingsRepository.save(settings)
    }
}
