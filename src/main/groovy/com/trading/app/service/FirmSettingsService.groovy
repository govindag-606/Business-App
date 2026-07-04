package com.trading.app.service
import groovy.transform.PackageScope

import com.trading.app.entity.FirmSettings
import com.trading.app.repository.FirmSettingsRepository
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate

@Service
@Transactional
class FirmSettingsService {

    @PackageScope final FirmSettingsRepository firmSettingsRepository

    FirmSettingsService(FirmSettingsRepository firmSettingsRepository) {
        this.firmSettingsRepository = firmSettingsRepository
    }

    // Tenant-scoped: Hibernate @TenantId restricts findAll() to the current firm's row.
    // Returns an in-memory default if the firm hasn't saved settings yet.
    FirmSettings getSettings() {
        def rows = firmSettingsRepository.findAll()
        if (!rows.isEmpty()) return rows.first()
        return new FirmSettings(
            firmName           : "My Trading Firm",
            ownerName          : "Owner",
            financialYearStart : LocalDate.now().withMonth(4).withDayOfMonth(1)
        )
    }

    FirmSettings saveSettings(FirmSettings settings) {
        def existing = firmSettingsRepository.findAll()
        if (!existing.isEmpty()) {
            settings.id = existing.first().id
        }
        settings.lastUpdated = new Date()
        firmSettingsRepository.save(settings)
    }
}
