package com.trading.app.security

import com.trading.app.repository.UserRepository
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Component
import org.springframework.web.servlet.HandlerInterceptor

// Populates TenantContext with the current authenticated user's id.
// One DB lookup per request (cache later if it becomes a bottleneck).
@Component
class TenantInterceptor implements HandlerInterceptor {

    private final UserRepository userRepository

    TenantInterceptor(UserRepository userRepository) {
        this.userRepository = userRepository
    }

    // Sentinel used for super ADMIN users: matches no owner_user_id, so admin visiting a
    // firm page (e.g. /parties) sees an empty list instead of everyone's data.
    private static final Long ADMIN_SENTINEL = -1L

    @Override
    boolean preHandle(HttpServletRequest req, HttpServletResponse resp, Object handler) {
        def auth = SecurityContextHolder.getContext().getAuthentication()
        if (auth != null && auth.isAuthenticated() && auth.getPrincipal() != "anonymousUser") {
            def user = userRepository.findByUsername(auth.getName()).orElse(null)
            if (user != null) {
                // Firm users (owner + sub-users) all resolve to the firm owner's id so
                // @TenantId-scoped queries return the firm's data. Sub-user rows carry
                // parentFirmUserId; owners have it null and use their own id.
                if (com.trading.app.security.Roles.isFirmRole(user.role)) {
                    TenantContext.setUserId(user.parentFirmUserId ?: user.id)
                } else {
                    TenantContext.setUserId(ADMIN_SENTINEL)
                }
            }
        }
        return true
    }

    @Override
    void afterCompletion(HttpServletRequest req, HttpServletResponse resp, Object handler, Exception ex) {
        TenantContext.clear()
    }
}
