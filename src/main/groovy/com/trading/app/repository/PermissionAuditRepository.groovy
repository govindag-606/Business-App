package com.trading.app.repository

import com.trading.app.entity.PermissionAudit
import org.springframework.data.jpa.repository.JpaRepository

interface PermissionAuditRepository extends JpaRepository<PermissionAudit, Long> {
    List<PermissionAudit> findByFirmIdOrderByChangedAtDesc(Long firmId)
    List<PermissionAudit> findByTargetUserIdOrderByChangedAtDesc(Long targetUserId)
}
