package com.trading.app.controller

import com.trading.app.repository.UserRepository
import com.trading.app.service.UserService
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.crypto.password.PasswordEncoder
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

    SelfServiceController(UserRepository userRepository,
                          UserService userService,
                          PasswordEncoder passwordEncoder) {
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
    String submit(@RequestParam String newPassword,
                  @RequestParam String confirmPassword,
                  RedirectAttributes redirectAttributes) {
        def user = currentUser()
        if (user == null) {
            redirectAttributes.addFlashAttribute("error", "Not signed in")
            return "redirect:/login"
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
        redirectAttributes.addFlashAttribute("success", "Password updated")
        // Land the user on a page that actually renders the success flash.
        // DashboardController bounces ADMIN to /admin/firms, which eats the flash;
        // route there directly so the message is visible on the first render.
        return user.role == com.trading.app.security.Roles.ADMIN ? "redirect:/admin/firms" : "redirect:/"
    }

    private com.trading.app.entity.User currentUser() {
        def auth = SecurityContextHolder.getContext().getAuthentication()
        if (auth == null || !auth.isAuthenticated() || auth.getPrincipal() == "anonymousUser") return null
        return userRepository.findByUsername(auth.getName()).orElse(null)
    }
}
