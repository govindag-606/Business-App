package com.trading.app.security

import org.hibernate.context.spi.CurrentTenantIdentifierResolver
import org.springframework.stereotype.Component

/**
 * Reads the current firm user's id from TenantContext ThreadLocal (populated
 * per-request by TenantInterceptor). Hibernate calls this resolver at the
 * moment each Session opens and applies the returned id to every query on
 * @TenantId-annotated entities.
 *
 * Sentinel -1L is returned when no user context exists (startup tasks,
 * background jobs, admin session) — this scopes queries to a tenant that
 * cannot exist as a real user id, so tenant-owned rows are invisible.
 */
@Component
class CurrentTenantResolver implements CurrentTenantIdentifierResolver<Long> {

    static final Long NO_TENANT_SENTINEL = -1L

    @Override
    Long resolveCurrentTenantIdentifier() {
        Long uid = TenantContext.getUserId()
        return uid != null ? uid : NO_TENANT_SENTINEL
    }

    @Override
    boolean validateExistingCurrentSessions() {
        return true
    }
}
