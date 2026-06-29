package com.trading.app.service

import com.trading.app.entity.FirmSettings
import com.trading.app.repository.FirmSettingsRepository
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate

@Service
@Transactional
class FirmSettingsService {

    private final FirmSettingsRepository firmSettingsRepository

    FirmSettingsService(FirmSettingsRepository firmSettingsRepository) {
        this.firmSettingsRepository = firmSettingsRepository
    }

    // Always returns something — if DB is empty (fresh start) returns an
    // in-memory default without persisting it.
    FirmSettings getSettings() {
        firmSettingsRepository.findById(1L).orElse(
            new FirmSettings(
                id                 : 1L,
                firmName           : "My Trading Firm",
                ownerName          : "Owner",
                financialYearStart : LocalDate.now().withMonth(4).withDayOfMonth(1)
            )
        )
    }

    FirmSettings saveSettings(FirmSettings settings) {
        settings.id          = 1L
        settings.lastUpdated = new Date()
        firmSettingsRepository.save(settings)
    }
}
