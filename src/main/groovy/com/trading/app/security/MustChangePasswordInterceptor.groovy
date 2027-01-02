package com.trading.app.security

import com.trading.app.entity.User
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

        def user = (req.getAttribute(SignedInUserFilter.USER) as User) ?: userRepository.findByUsername(auth.getName()).orElse(null)
        if (user == null || !user.mustChangePassword) return true

        // /me/change-password is open to every authenticated user, so sub-users (who cannot
        // reach /admin/users/**) also have a path out of the forced-change flow.
        if (path == "/me/change-password") return true

        resp.sendRedirect(req.contextPath + "/me/change-password")
        return false
    }
}
