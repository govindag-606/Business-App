package com.trading.app.repository

import com.trading.app.entity.FirmSettings
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.stereotype.Repository

@Repository
interface FirmSettingsRepository extends JpaRepository<FirmSettings, Long> {
    /**
     * Get the singleton firm settings record for the CURRENT tenant.
     * Hibernate @TenantId filter scopes this to the authenticated user's firm.
     * Returns empty if not yet configured, OR if called with no tenant context.
     */
    @Query("SELECT f FROM FirmSettings f ORDER BY f.id LIMIT 1")
    Optional<FirmSettings> findFirst()

    /**
     * Non-tenant-filtered: returns every firm's settings regardless of context.
     * Native query bypasses Hibernate's @TenantId filter.
     * ONLY for background jobs (BackupSchedulerService) that must iterate all tenants.
     * NEVER call from user-facing request paths — leaks data across firms.
     */
    @Query(value = "SELECT * FROM firm_settings", nativeQuery = true)
    List<FirmSettings> findAllAcrossTenants()
}
