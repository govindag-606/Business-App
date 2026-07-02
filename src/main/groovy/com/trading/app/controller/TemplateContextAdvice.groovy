package com.trading.app.controller

import org.springframework.security.core.Authentication
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.bind.annotation.ControllerAdvice
import org.springframework.web.bind.annotation.ModelAttribute

// Thymeleaf 3.1 removed #request from default expression objects, so templates
// can't use #request.remoteUser or #request.isUserInRole(). Instead we expose
// currentUsername / isAdmin as model attributes on every rendered view.
@ControllerAdvice
class TemplateContextAdvice {

    @ModelAttribute("currentUsername")
    String currentUsername() {
        def auth = SecurityContextHolder.getContext().getAuthentication()
        if (auth == null || !auth.isAuthenticated()) return null
        if (auth.getPrincipal() == "anonymousUser") return null
        return auth.getName()
    }

    @ModelAttribute("isAdmin")
    boolean isAdmin() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication()
        if (auth == null) return false
        return auth.getAuthorities().any { it.getAuthority() == "ROLE_ADMIN" }
    }
}
