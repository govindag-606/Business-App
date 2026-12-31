package com.trading.app.config

import com.trading.app.security.MustChangePasswordInterceptor
import com.trading.app.security.TenantInterceptor
import org.springframework.context.annotation.Configuration
import org.springframework.web.servlet.config.annotation.InterceptorRegistry
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer

@Configuration
class WebConfig implements WebMvcConfigurer {

    private final TenantInterceptor tenantInterceptor
    private final MustChangePasswordInterceptor mustChangePasswordInterceptor

    WebConfig(TenantInterceptor tenantInterceptor,
              MustChangePasswordInterceptor mustChangePasswordInterceptor) {
        this.tenantInterceptor = tenantInterceptor
        this.mustChangePasswordInterceptor = mustChangePasswordInterceptor
    }

    @Override
    void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(tenantInterceptor)
        // Must run AFTER TenantInterceptor sets context, so the redirect target can still
        // resolve the current user cleanly.
        registry.addInterceptor(mustChangePasswordInterceptor)
    }

    // static-path-pattern=/static/** hides /favicon.ico; re-expose it explicitly
    // so browsers stop 404-ing (and spamming the exception handler).
    @Override
    void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler("/favicon.ico")
                .addResourceLocations("classpath:/static/favicon.ico")
    }
}
