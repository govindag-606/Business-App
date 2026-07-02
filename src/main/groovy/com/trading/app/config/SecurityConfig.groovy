package com.trading.app.config

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.util.matcher.AntPathRequestMatcher

@Configuration
class SecurityConfig {

    @Bean
    SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
            .authorizeHttpRequests { auth ->
                auth
                    .requestMatchers("/static/**", "/css/**", "/js/**",
                                     "/images/**", "/webjars/**", "/favicon.ico").permitAll()
                    .requestMatchers("/login", "/login?**").permitAll()
                    // H2 console kept open — app is bound to 127.0.0.1, dev-only tool.
                    .requestMatchers(AntPathRequestMatcher.antMatcher("/h2-console/**")).permitAll()
                    .requestMatchers("/admin/**").hasRole("ADMIN")
                    .anyRequest().authenticated()
            }
            .formLogin { login ->
                login.loginPage("/login")
                     .loginProcessingUrl("/login")
                     .defaultSuccessUrl("/", false)
                     .failureUrl("/login?error")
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
}
