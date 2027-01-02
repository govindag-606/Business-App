package com.trading.app.controller

import com.trading.app.repository.UserRepository
import com.trading.app.service.UserService
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.CredentialsContainer
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.core.userdetails.UserDetailsService
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.web.context.HttpSessionSecurityContextRepository
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.mvc.support.RedirectAttributes

// /me/** routes available to every authenticated user, including sub-users who cannot
// reach /admin/users/**. MustChangePasswordInterceptor redirects to /me/change-password.
@Controller
@RequestMapping("/me")
class SelfServiceController {

    private final UserRepository userRepository
    private final UserService userService
    private final PasswordEncoder passwordEncoder
    private final UserDetailsService userDetailsService

    SelfServiceController(UserRepository userRepository,
                          UserService userService,
                          PasswordEncoder passwordEncoder,
                          UserDetailsService userDetailsService) {
        this.userDetailsService = userDetailsService
        this.userRepository = userRepository
        this.userService = userService
        this.passwordEncoder = passwordEncoder
    }

    @GetMapping("/change-password")
    String form(Model model, RedirectAttributes redirectAttributes) {
        def user = currentUser()
        if (user == null) {
            redirectAttributes.addFlashAttribute("error", "Not signed in")
            return "redirect:/login"
        }
        model.addAttribute("user", user)
        model.addAttribute("selfService", true)
        return "admin-change-password"
    }

    @PostMapping("/change-password")
    String submit(@RequestParam(required = false) String currentPassword,
                  @RequestParam String newPassword,
                  @RequestParam String confirmPassword,
                  RedirectAttributes redirectAttributes,
                  HttpServletRequest request, HttpServletResponse response) {
        def user = currentUser()
        if (user == null) {
            redirectAttributes.addFlashAttribute("error", "Not signed in")
            return "redirect:/login"
        }
        if (!user.mustChangePassword && !passwordEncoder.matches(currentPassword ?: "", user.passwordHash)) {
            redirectAttributes.addFlashAttribute("error", "Current password is not correct")
            return "redirect:/me/change-password"
        }
        if (!newPassword || newPassword.length() < 6) {
            redirectAttributes.addFlashAttribute("error", "Password must be at least 6 characters")
            return "redirect:/me/change-password"
        }
        if (newPassword != confirmPassword) {
            redirectAttributes.addFlashAttribute("error", "Passwords do not match")
            return "redirect:/me/change-password"
        }
        userService.updatePassword(user.id, passwordEncoder.encode(newPassword))
        keepThisSession(user.username, request, response)
        redirectAttributes.addFlashAttribute("success", "Password updated")
        // Land the user on a page that actually renders the success flash.
        // DashboardController bounces ADMIN to /admin/firms, which eats the flash;
        // route there directly so the message is visible on the first render.
        return user.role == com.trading.app.security.Roles.ADMIN ? "redirect:/admin/firms" : "redirect:/"
    }

    // The new password ends every session made with the old one (SignedInUserFilter); this one gets the new login.
    private void keepThisSession(String username, HttpServletRequest request, HttpServletResponse response) {
        def login = userDetailsService.loadUserByUsername(username)
        def context = SecurityContextHolder.createEmptyContext()
        context.authentication = UsernamePasswordAuthenticationToken.authenticated(login, null, login.authorities)
        (login as CredentialsContainer).eraseCredentials()
        SecurityContextHolder.context = context
        new HttpSessionSecurityContextRepository().saveContext(context, request, response)
    }

    private com.trading.app.entity.User currentUser() {
        def auth = SecurityContextHolder.getContext().getAuthentication()
        if (auth == null || !auth.isAuthenticated() || auth.getPrincipal() == "anonymousUser") return null
        return userRepository.findByUsername(auth.getName()).orElse(null)
    }
}
