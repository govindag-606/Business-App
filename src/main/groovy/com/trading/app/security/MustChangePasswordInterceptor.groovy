package com.trading.app.security

import com.trading.app.repository.UserRepository
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Component
import org.springframework.web.servlet.HandlerInterceptor

/**
 * Forces a signed-in user with User.mustChangePassword = true to the change-password form
 * before any other page is served. Seeded-admin flow: first boot generates a one-time
 * password + sets the flag; after this interceptor sends admin to the form and the form
 * updates the password, the flag is cleared and normal navigation resumes.
 */
@Component
class MustChangePasswordInterceptor implements HandlerInterceptor {

    private final UserRepository userRepository

    MustChangePasswordInterceptor(UserRepository userRepository) {
        this.userRepository = userRepository
    }

    // Paths allowed through while the flag is set — the change-password page itself,
    // logout, static assets, the login page and the error handler.
    private static final List<String> ALLOWED_PREFIXES = [
        "/login", "/logout", "/error", "/favicon.ico",
        "/css/", "/js/", "/images/", "/static/", "/webjars/"
    ]

    @Override
    boolean preHandle(HttpServletRequest req, HttpServletResponse resp, Object handler) {
        def auth = SecurityContextHolder.getContext().getAuthentication()
        if (auth == null || !auth.isAuthenticated() || auth.getPrincipal() == "anonymousUser") return true

        String path = req.requestURI
        if (ALLOWED_PREFIXES.any { path.startsWith(it) }) return true

        def user = userRepository.findByUsername(auth.getName()).orElse(null)
        if (user == null || !user.mustChangePassword) return true

        // The change-password form and its POST handler are the only in-app targets allowed.
        if (path == "/admin/users/${user.id}/change-password" as String) return true

        resp.sendRedirect(req.contextPath + "/admin/users/${user.id}/change-password")
        return false
    }
}
