package com.trading.app.controller

import com.trading.app.dto.UserForm
import com.trading.app.entity.Account
import com.trading.app.entity.AccountType
import com.trading.app.entity.User
import com.trading.app.repository.AccountRepository
import com.trading.app.repository.UserRepository
import com.trading.app.service.UserService
import jakarta.validation.Valid
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.validation.BindingResult
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.mvc.support.RedirectAttributes

@Controller
@RequestMapping("/admin/users")
class AdminUserController {

    private final UserRepository userRepository
    private final PasswordEncoder passwordEncoder
    private final AccountRepository accountRepository
    private final UserService userService

    AdminUserController(UserRepository userRepository,
                        PasswordEncoder passwordEncoder,
                        AccountRepository accountRepository,
                        UserService userService) {
        this.userRepository = userRepository
        this.passwordEncoder = passwordEncoder
        this.accountRepository = accountRepository
        this.userService = userService
    }

    @GetMapping
    String list(Model model) {
        model.addAttribute("users", userRepository.findAllByOrderByUsernameAsc())
        return "admin-users"
    }

    @GetMapping("/new")
    String newForm(Model model) {
        model.addAttribute("form", new UserForm())
        return "admin-user-form"
    }

    @PostMapping
    String create(@ModelAttribute("form") @Valid UserForm form,
                  BindingResult result,
                  RedirectAttributes redirectAttributes,
                  Model model) {
        if (userRepository.existsByUsername(form.username)) {
            result.rejectValue("username", "duplicate", "Username already exists")
        }
        if (result.hasErrors()) {
            return "admin-user-form"
        }
        def newUser = userRepository.save(new User(
            username     : form.username,
            passwordHash : passwordEncoder.encode(form.password),
            role         : "FIRM",
            firmName     : form.firmName,
            active       : true
        ))
        // Seed a default Cash account for the firm so /accounts isn't empty on first login.
        // Explicit ownerUserId — @PrePersist listener would otherwise stamp the admin's sentinel.
        accountRepository.save(new Account(
            ownerUserId    : newUser.id,
            name           : "Cash in Hand",
            type           : AccountType.CASH,
            openingBalance : 0.0,
            active         : true
        ))
        redirectAttributes.addFlashAttribute("success",
            "Firm user '${form.username}' created. Share username + password with them.")
        return "redirect:/admin/users"
    }

    @PostMapping("/{id}/delete")
    String delete(@PathVariable Long id, RedirectAttributes redirectAttributes) {
        try {
            // Authorization: only ADMIN can delete users
            def auth = SecurityContextHolder.getContext().getAuthentication()
            if (auth == null || !auth.getAuthorities().any { it.getAuthority() == "ROLE_ADMIN" }) {
                redirectAttributes.addFlashAttribute("error", "Unauthorized")
                return "redirect:/admin/users"
            }

            def currentUser = userRepository.findByUsername(auth.getName()).orElse(null)
            userService.deleteUserAndFirmData(id, currentUser?.id)
            redirectAttributes.addFlashAttribute("success",
                "User and all their firm data deleted.")
        } catch (IllegalArgumentException e) {
            redirectAttributes.addFlashAttribute("error", e.message)
        } catch (Exception e) {
            redirectAttributes.addFlashAttribute("error",
                "Failed to delete user: ${e.message}")
        }
        return "redirect:/admin/users"
    }

    @GetMapping("/{id}/change-password")
    String changePasswordForm(@PathVariable Long id, Model model, RedirectAttributes redirectAttributes) {
        def user = userRepository.findById(id).orElse(null)
        if (user == null) {
            redirectAttributes.addFlashAttribute("error", "User not found")
            return "redirect:/admin/users"
        }
        model.addAttribute("user", user)
        return "admin-change-password"
    }

    @PostMapping("/{id}/change-password")
    String changePassword(@PathVariable Long id,
                         @RequestParam String newPassword,
                         @RequestParam String confirmPassword,
                         RedirectAttributes redirectAttributes) {
        // Authorization: ADMIN or self
        def auth = SecurityContextHolder.getContext().getAuthentication()
        def currentUser = userRepository.findByUsername(auth.getName()).orElse(null)
        boolean isAdmin = auth?.getAuthorities()?.any { it.getAuthority() == "ROLE_ADMIN" } ?: false

        if (!isAdmin && currentUser?.id != id) {
            redirectAttributes.addFlashAttribute("error", "Cannot change password for other users")
            return "redirect:/admin/users"
        }

        def user = userRepository.findById(id).orElse(null)
        if (user == null) {
            redirectAttributes.addFlashAttribute("error", "User not found")
            return "redirect:/admin/users"
        }
        if (!newPassword || newPassword.length() < 6) {
            redirectAttributes.addFlashAttribute("error", "Password must be at least 6 characters")
            return "redirect:/admin/users/${id}/change-password"
        }
        if (newPassword != confirmPassword) {
            redirectAttributes.addFlashAttribute("error", "Passwords do not match")
            return "redirect:/admin/users/${id}/change-password"
        }
        user.passwordHash = passwordEncoder.encode(newPassword)
        userRepository.save(user)
        redirectAttributes.addFlashAttribute("success",
            "Password updated for '${user.username}'")
        return "redirect:/admin/users"
    }
}
