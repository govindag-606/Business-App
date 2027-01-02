package com.trading.app.controller

import com.trading.app.security.Capabilities
import jakarta.servlet.http.HttpServletRequest
import org.springframework.security.core.Authentication
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.bind.annotation.ControllerAdvice
import org.springframework.web.bind.annotation.ModelAttribute

// Thymeleaf 3.1 removed #request from default expression objects, so templates
// can't use #request.remoteUser or #request.isUserInRole(). Instead we expose
// role/capability flags as model attributes on every rendered view.
@ControllerAdvice
class TemplateContextAdvice {

    @ModelAttribute("currentUsername")
    String currentUsername() {
        def auth = SecurityContextHolder.getContext().getAuthentication()
        if (auth == null || !auth.isAuthenticated()) return null
        if (auth.getPrincipal() == "anonymousUser") return null
        return auth.getName()
    }

    // For the menu: the address of the page and its ?type=
    @ModelAttribute("menuPath")
    String menuPath(HttpServletRequest request) { request.requestURI }

    @ModelAttribute("menuType")
    String menuType(HttpServletRequest request) { request.getParameter("type") }

    @ModelAttribute("isAdmin")
    boolean isAdmin()      { hasAuth("ROLE_ADMIN") }

    @ModelAttribute("isFirmAdmin")
    boolean isFirmAdmin()  { hasAuth("ROLE_FIRM_ADMIN") }

    @ModelAttribute("canEdit")
    boolean canEdit()      { hasAuth("ROLE_FIRM_EDITOR") }

    @ModelAttribute("canDelete")
    boolean canDelete()    { hasAuth("ROLE_FIRM_ADMIN") }

    @ModelAttribute("canExport")
    boolean canExport()    { hasAuth(Capabilities.authority(Capabilities.CAN_EXPORT)) }

    @ModelAttribute("canBackupRestore")
    boolean canBackupRestore() { hasAuth("ROLE_FIRM_ADMIN") }

    @ModelAttribute("canImportBill")
    boolean canImportBill()    { hasAuth(Capabilities.authority(Capabilities.CAN_IMPORT_BILL)) }

    @ModelAttribute("canManageUsers")
    boolean canManageUsers()   { hasAuth(Capabilities.authority(Capabilities.CAN_MANAGE_USERS)) }

    private static boolean hasAuth(String authority) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication()
        if (auth == null) return false
        return auth.getAuthorities().any { it.getAuthority() == authority }
    }
}
