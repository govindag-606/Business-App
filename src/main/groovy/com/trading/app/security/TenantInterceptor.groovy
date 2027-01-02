package com.trading.app.security

import com.trading.app.entity.User
import com.trading.app.repository.UserRepository
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Component
import org.springframework.web.servlet.HandlerInterceptor
import org.springframework.web.servlet.HandlerMapping

// Populates TenantContext with the current authenticated user's firm id.
// One DB lookup per request (cache later if it becomes a bottleneck).
@Component
class TenantInterceptor implements HandlerInterceptor {

    private final UserRepository userRepository

    TenantInterceptor(UserRepository userRepository) {
        this.userRepository = userRepository
    }

    // Sentinel used for super ADMIN users (and anonymous): matches no firm_id, so a
    // page that iterates tenant-scoped queries sees an empty list instead of everyone's data.
    private static final Long ADMIN_SENTINEL = -1L

    @Override
    boolean preHandle(HttpServletRequest req, HttpServletResponse resp, Object handler) {
        def auth = SecurityContextHolder.getContext().getAuthentication()
        if (auth != null && auth.isAuthenticated() && auth.getPrincipal() != "anonymousUser") {
            def user = (req.getAttribute(SignedInUserFilter.USER) as User) ?: userRepository.findByUsername(auth.getName()).orElse(null)
            if (user != null) {
                // Every firm user (FIRM_ADMIN/FIRM_EDITOR/FIRM_VIEWER) now carries firmId
                // directly on the user row; global ADMIN has firmId == null.
                if (Roles.isFirmRole(user.role) && user.firmId != null) {
                    TenantContext.setUserId(user.firmId)
                } else {
                    Long managed = user.role == Roles.ADMIN ? managedFirmId(req) : null
                    TenantContext.setUserId(managed ?: ADMIN_SENTINEL)
                }
            }
        }
        return true
    }

    // On /admin/firms/{firmId}/users the ADMIN works inside that one firm, so its capability rows must be visible.
    private static Long managedFirmId(HttpServletRequest req) {
        String pattern = req.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE)?.toString()
        if (!pattern?.startsWith("/admin/firms/{firmId}/users")) return null
        Map vars = req.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE) as Map
        String firmId = vars?.get("firmId")
        return firmId?.isLong() ? firmId.toLong() : null
    }

    @Override
    void afterCompletion(HttpServletRequest req, HttpServletResponse resp, Object handler, Exception ex) {
        TenantContext.clear()
    }
}
