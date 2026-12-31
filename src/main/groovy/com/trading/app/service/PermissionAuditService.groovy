package com.trading.app.service

import com.trading.app.entity.PermissionAudit
import com.trading.app.repository.PermissionAuditRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

// Append-only writer for permission_audit. All mutation services call this on
// every role / capability / active change so the history is complete.
@Service
class PermissionAuditService {

    private final PermissionAuditRepository repo

    PermissionAuditService(PermissionAuditRepository repo) {
        this.repo = repo
    }

    @Transactional
    void record(Long ownerUserId, Long targetUserId, Long changedByUserId,
                String changeType, String oldValue, String newValue) {
        repo.save(new PermissionAudit(
            ownerUserId: ownerUserId,
            targetUserId: targetUserId,
            changedByUserId: changedByUserId,
            changeType: changeType,
            oldValue: oldValue,
            newValue: newValue,
            changedAt: new Date()
        ))
    }
}
