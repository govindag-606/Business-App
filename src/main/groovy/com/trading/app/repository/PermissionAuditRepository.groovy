package com.trading.app.repository

import com.trading.app.entity.PermissionAudit
import org.springframework.data.jpa.repository.JpaRepository

interface PermissionAuditRepository extends JpaRepository<PermissionAudit, Long> {
    List<PermissionAudit> findByOwnerUserIdOrderByChangedAtDesc(Long ownerUserId)
    List<PermissionAudit> findByTargetUserIdOrderByChangedAtDesc(Long targetUserId)
}
