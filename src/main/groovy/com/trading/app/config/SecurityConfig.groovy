package com.trading.app.config

import com.trading.app.repository.UserRepository
import com.trading.app.security.SignedInUserFilter
import com.trading.app.service.UserDetailsServiceImpl
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.access.intercept.AuthorizationFilter
import org.springframework.security.web.authentication.ExceptionMappingAuthenticationFailureHandler
import org.springframework.security.web.util.matcher.AntPathRequestMatcher

@Configuration
// Enables @PreAuthorize/@PostAuthorize on service and controller methods. Before this was
// added the annotations in the codebase were silently ignored — path matchers below were
// the only gate. Both layers are intentional: paths are the broad net, annotations the
// fine-grained override (e.g. per-delete, per-capability).
@EnableMethodSecurity
class SecurityConfig {

    @Bean
    SecurityFilterChain filterChain(HttpSecurity http, UserRepository users, UserDetailsServiceImpl logins) throws Exception {
        http
            .authorizeHttpRequests { auth ->
                auth
                    .requestMatchers("/static/**", "/css/**", "/js/**",
                                     "/images/**", "/webjars/**", "/favicon.ico",
                                     "/.well-known/**").permitAll()
                    .requestMatchers("/login", "/login?**").permitAll()
                    // Self-service for every authenticated user (change own password etc.)
                    .requestMatchers("/me/**").authenticated()
                    // H2 console: gated by super ADMIN role. RUNSCRIPT there is effectively RCE,
                    // so anonymous access is unsafe even on 127.0.0.1 (any local user or XSS
                    // pivot could reach it). Console is still bound to /h2-console/**.
                    .requestMatchers(AntPathRequestMatcher.antMatcher("/h2-console/**")).hasRole("ADMIN")
                    .requestMatchers("/admin/**").hasRole("ADMIN")
                    // FIRM_ADMIN manages sub-users of their own firm — carries CAP_MANAGE_USERS.
                    .requestMatchers("/firm/users/**").hasAuthority("CAP_MANAGE_USERS")
                    // Capability-gated firm features. @PreAuthorize on these same endpoints
                    // acts as defence-in-depth and is required because paths may evolve.
                    .requestMatchers("/backup", "/backup/**").hasRole("FIRM_ADMIN")
                    // Every CSV download: /transactions, /daily-ledger, /balance-sheet, /account-ledger/{id}, ...
                    .requestMatchers("/*/export", "/*/*/export").hasAuthority("CAP_EXPORT")
                    .requestMatchers("/transactions/import-bill/**").hasAuthority("CAP_IMPORT_BILL")
                    .anyRequest().authenticated()
            }
            .addFilterBefore(new SignedInUserFilter(users, logins), AuthorizationFilter)
            .formLogin { login ->
                login.loginPage("/login")
                     .loginProcessingUrl("/login")
                     .defaultSuccessUrl("/", false)
                     .failureHandler(authenticationFailureHandler())
                     .permitAll()
            }
            .logout { logout ->
                logout.logoutSuccessUrl("/login?logout").permitAll()
            }
            // ponytail: CSRF disabled. Reason: app binds to 127.0.0.1 (see application.properties),
            // 6 existing forms use plain `method="post"` without `th:action`, so enabling CSRF would
            // require touching each form to add a hidden _csrf token. Re-enable + fix forms when
            // exposing beyond localhost (change server.address, then convert forms).
            .csrf { it.disable() }
            // H2 console renders in an iframe.
            .headers { it.frameOptions { it.sameOrigin() } }
        return http.build()
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder()
    }

    // DisabledException (thrown by UserDetailsServiceImpl for deactivated users or deactivated
    // firm owners) → /login?disabled; everything else falls through to /login?error.
    @Bean
    ExceptionMappingAuthenticationFailureHandler authenticationFailureHandler() {
        def handler = new ExceptionMappingAuthenticationFailureHandler()
        handler.setExceptionMappings([
            "org.springframework.security.authentication.DisabledException": "/login?disabled"
        ])
        handler.setDefaultFailureUrl("/login?error")
        return handler
    }
}
