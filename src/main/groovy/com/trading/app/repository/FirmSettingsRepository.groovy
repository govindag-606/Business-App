package com.trading.app.repository

import com.trading.app.entity.FirmSettings
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.stereotype.Repository

@Repository
interface FirmSettingsRepository extends JpaRepository<FirmSettings, Long> {
}
