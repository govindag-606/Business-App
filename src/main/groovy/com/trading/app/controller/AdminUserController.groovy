package com.trading.app.controller

import com.trading.app.dto.UserForm
import com.trading.app.entity.account.Account
import com.trading.app.entity.account.AccountType
import com.trading.app.entity.User
import com.trading.app.repository.AccountRepository
import com.trading.app.repository.UserRepository
import com.trading.app.service.ChartOfAccountsSeeder
import com.trading.app.service.UserService
import jakarta.validation.Valid
import org.springframework.security.access.prepost.PreAuthorize
import jakarta.persistence.EntityManager
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Controller
import org.springframework.transaction.annotation.Transactional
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
    private final EntityManager entityManager
    private final ChartOfAccountsSeeder chartOfAccountsSeeder

    AdminUserController(UserRepository userRepository,
                        PasswordEncoder passwordEncoder,
                        AccountRepository accountRepository,
                        UserService userService,
                        EntityManager entityManager,
                        ChartOfAccountsSeeder chartOfAccountsSeeder) {
        this.userRepository = userRepository
        this.passwordEncoder = passwordEncoder
        this.accountRepository = accountRepository
        this.userService = userService
        this.entityManager = entityManager
        this.chartOfAccountsSeeder = chartOfAccountsSeeder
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
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    String create(@ModelAttribute("form") @Valid UserForm form,
                  BindingResult result,
                  RedirectAttributes redirectAttributes,
                  Model model) {
        // Check for active or soft-deleted users with same username
        if (userRepository.existsByUsername(form.username)) {
            result.rejectValue("username", "duplicate", "Username already exists")
        }
        if (userRepository.findByUsernameIncludingDeleted(form.username).isPresent()) {
            result.rejectValue("username", "duplicate", "Username was previously used and cannot be reused")
        }
        if (result.hasErrors()) {
            return "admin-user-form"
        }
        def newUser = userRepository.save(new User(
            username     : form.username,
            passwordHash : passwordEncoder.encode(form.password),
            role         : com.trading.app.security.Roles.FIRM_ADMIN,
            firmName     : form.firmName,
            active       : true
        ))
        // Seed a default Cash account via native SQL to bypass @TenantId validation.
        // Admin (-1) is seeding data for tenant newUser.id; entity-level validation blocks this.
        entityManager.createNativeQuery(
            'INSERT INTO ACCOUNT (OWNER_USER_ID, NAME, TYPE, OPENING_BALANCE, ACTIVE, DATE_CREATED, LAST_UPDATED, VERSION) ' +
            'VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)')
            .setParameter(1, newUser.id)
            .setParameter(2, "Cash in Hand")
            .setParameter(3, AccountType.CASH.name())
            .setParameter(4, 0.0)
            .setParameter(5, true)
            .setParameter(6, new Date())
            .setParameter(7, new Date())
            .setParameter(8, 0L)
            .executeUpdate()
        entityManager.flush()

        // Seed the standard chart of accounts (Debtors, Creditors, Capital, Sales, Rent, …)
        // for this firm so journal postings have the right ledger accounts to settle on.
        chartOfAccountsSeeder.seedForUser(newUser.id)

        // Seed an internal "Walk-in Customer" party so walk-in POS transactions have a stable FK
        // target. Hidden from party dropdowns/lists by PartyService; never user-editable through
        // the normal party CRUD surface (only the one row carries is_walk_in=true).
        entityManager.createNativeQuery(
            'INSERT INTO PARTY (OWNER_USER_ID, NAME, TYPE, CATEGORY, IS_WALK_IN, ' +
            'CURRENT_BALANCE, ADVANCE_RECEIVED, ADVANCE_GIVEN, OPENING_BALANCE, ' +
            'DATE_CREATED, LAST_UPDATED, VERSION) ' +
            'VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12)')
            .setParameter(1, newUser.id)
            .setParameter(2, "Walk-in Customer")
            .setParameter(3, com.trading.app.entity.party.PartyType.BUYER.name())
            .setParameter(4, com.trading.app.entity.party.PartyCategory.INDIVIDUAL.name())
            .setParameter(5, true)
            .setParameter(6, 0.0)
            .setParameter(7, 0.0)
            .setParameter(8, 0.0)
            .setParameter(9, 0.0)
            .setParameter(10, new Date())
            .setParameter(11, new Date())
            .setParameter(12, 0L)
            .executeUpdate()
        entityManager.flush()

        redirectAttributes.addFlashAttribute("success",
            "Firm user '${form.username}' created. Share username + password with them.")
        return "redirect:/admin/users"
    }

    @PostMapping("/{id}/delete")
    @PreAuthorize("hasRole('ADMIN')")
    String delete(@PathVariable Long id, RedirectAttributes redirectAttributes) {
        try {
            // Get current admin user
            def auth = SecurityContextHolder.getContext().getAuthentication()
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
    @PreAuthorize("hasRole('ADMIN')")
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
    @PreAuthorize("hasRole('ADMIN') or @userService.isCurrentUser(#id)")
    String changePassword(@PathVariable Long id,
                         @RequestParam String newPassword,
                         @RequestParam String confirmPassword,
                         RedirectAttributes redirectAttributes) {
        // Authorization enforced by @PreAuthorize

        if (!newPassword || newPassword.length() < 6) {
            redirectAttributes.addFlashAttribute("error", "Password must be at least 6 characters")
            return "redirect:/admin/users/${id}/change-password"
        }
        if (newPassword != confirmPassword) {
            redirectAttributes.addFlashAttribute("error", "Passwords do not match")
            return "redirect:/admin/users/${id}/change-password"
        }
        try {
            userService.updatePassword(id, passwordEncoder.encode(newPassword))
            redirectAttributes.addFlashAttribute("success", "Password updated")
        } catch (IllegalArgumentException e) {
            redirectAttributes.addFlashAttribute("error", e.message)
        }
        return "redirect:/admin/users"
    }

    @PostMapping("/{id}/activate")
    @PreAuthorize("hasRole('ADMIN')")
    String activate(@PathVariable Long id, RedirectAttributes flash) {
        return setActive(id, true, flash)
    }

    @PostMapping("/{id}/deactivate")
    @PreAuthorize("hasRole('ADMIN')")
    String deactivate(@PathVariable Long id, RedirectAttributes flash) {
        return setActive(id, false, flash)
    }

    private String setActive(Long id, boolean active, RedirectAttributes flash) {
        def user = userRepository.findById(id).orElse(null)
        if (user == null) {
            flash.addFlashAttribute("error", "User not found")
            return "redirect:/admin/users"
        }
        if (user.role == com.trading.app.security.Roles.ADMIN) {
            flash.addFlashAttribute("error", "System admin cannot be deactivated")
            return "redirect:/admin/users"
        }
        if (user.parentFirmUserId != null) {
            flash.addFlashAttribute("error", "Manage sub-user status from the firm's own user page")
            return "redirect:/admin/users"
        }
        user.active = active
        userRepository.save(user)
        flash.addFlashAttribute("success", active ? "Firm reactivated." : "Firm deactivated.")
        return "redirect:/admin/users"
    }
}
