package com.trading.app.security

// ThreadLocal holder for the currently-authenticated user's id.
// Populated per-request by TenantInterceptor, read by CurrentTenantResolver
// (to enable Hibernate @TenantId filtering) and used to stamp new rows.
class TenantContext {

    private static final ThreadLocal<Long> CURRENT_USER_ID = new ThreadLocal<>()

    static void setUserId(Long userId) {
        CURRENT_USER_ID.set(userId)
    }

    static Long getUserId() {
        return CURRENT_USER_ID.get()
    }

    static void clear() {
        CURRENT_USER_ID.remove()
    }
}
