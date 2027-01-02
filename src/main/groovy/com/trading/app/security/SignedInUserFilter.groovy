package com.trading.app.security

import com.trading.app.entity.User
import com.trading.app.repository.UserRepository
import com.trading.app.service.UserDetailsServiceImpl
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.security.authentication.AnonymousAuthenticationToken
import org.springframework.security.core.Authentication
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler
import org.springframework.web.filter.OncePerRequestFilter

/**
 * Ends a session whose login, firm, role, ticked rights or password changed after it signed in.
 * A filter and not an interceptor: the address rules in SecurityConfig decide before any interceptor runs.
 * Not a @Component: Spring Boot would then also run it outside the security chain.
 */
class SignedInUserFilter extends OncePerRequestFilter {

    /** The user read here, for the interceptors, so that they do not read it again. */
    static final String USER = "${SignedInUserFilter.name}.USER"

    private final UserRepository users
    private final UserDetailsServiceImpl logins

    SignedInUserFilter(UserRepository users, UserDetailsServiceImpl logins) {
        this.users = users
        this.logins = logins
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse resp, FilterChain chain) {
        Authentication auth = SecurityContextHolder.context.authentication
        if (auth == null || auth instanceof AnonymousAuthenticationToken) {
            chain.doFilter(req, resp)
            return
        }
        User user = users.findAllowedToSignIn(auth.name).orElse(null)
        if (user != null && unchanged(auth, user)) {
            req.setAttribute(USER, user)
            chain.doFilter(req, resp)
            return
        }
        new SecurityContextLogoutHandler().logout(req, resp, auth)
        // Only the opening of a page asks for text/html; a script gets a status it can read.
        if (req.getHeader("Accept")?.contains("text/html")) {
            resp.sendRedirect(req.contextPath + "/login?ended")
        } else {
            resp.status = HttpServletResponse.SC_UNAUTHORIZED
            resp.contentType = "application/json"
            resp.writer.write('{"error": "Your session has ended. Please sign in again."}')
        }
    }

    private boolean unchanged(Authentication auth, User user) {
        auth.principal instanceof SignedInUser &&
            (auth.principal as SignedInUser).signedInWith == user.passwordHash &&
            (auth.authorities*.authority as Set) == (logins.rightsOf(user)*.authority as Set)
    }
}
