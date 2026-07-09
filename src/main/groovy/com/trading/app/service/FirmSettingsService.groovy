package com.trading.app.service
import groovy.transform.PackageScope

import com.trading.app.entity.FirmSettings
import com.trading.app.exception.ValidationException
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
    @PackageScope final Validator validator

    FirmSettingsService(FirmSettingsRepository firmSettingsRepository, UserRepository userRepository, Validator validator) {
        this.firmSettingsRepository = firmSettingsRepository
        this.userRepository = userRepository
        this.validator = validator
    }

    // Tenant-scoped: Hibernate @TenantId restricts findAll() to the current firm's row.
    // Returns an in-memory default if the firm hasn't saved settings yet,
    // pre-filled from the firm name the admin entered at user creation.
    FirmSettings getSettings() {
        def rows = firmSettingsRepository.findAll()
        if (!rows.isEmpty()) return rows.first()
        Long userId = TenantContext.getUserId()
        def user = (userId != null && userId != -1L) ? userRepository.findById(userId).orElse(null) : null
        return new FirmSettings(
            firmName           : user?.firmName ?: "My Trading Firm",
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

        def existing = firmSettingsRepository.findAll()
        if (!existing.isEmpty()) {
            settings.id = existing.first().id
        }
        settings.lastUpdated = new Date()
        firmSettingsRepository.save(settings)
    }
}
