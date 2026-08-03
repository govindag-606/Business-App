package com.trading.app.repository

import com.trading.app.entity.FirmSettings
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.stereotype.Repository

@Repository
interface FirmSettingsRepository extends JpaRepository<FirmSettings, Long> {
    /**
     * Get the singleton firm settings record.
     * There is only one FirmSettings per tenant. Returns empty if not yet configured.
     */
    @Query("SELECT f FROM FirmSettings f ORDER BY f.id LIMIT 1")
    Optional<FirmSettings> findFirst()
}
