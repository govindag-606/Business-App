package com.trading.app.controller

import com.trading.app.dto.UserForm
import com.trading.app.entity.Firm
import com.trading.app.entity.User
import com.trading.app.entity.account.AccountType
import com.trading.app.repository.FirmRepository
import com.trading.app.repository.UserRepository
import com.trading.app.service.ChartOfAccountsSeeder
import com.trading.app.service.UserService
import jakarta.persistence.EntityManager
import jakarta.validation.Valid
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Controller
import org.springframework.transaction.annotation.Transactional
import org.springframework.ui.Model
import org.springframework.validation.BindingResult
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.mvc.support.RedirectAttributes

// Global ADMIN screens.
//   /admin/firms           — list, create, soft-delete, activate/deactivate firms
//   /admin/users/{id}/...  — password reset + activate/deactivate on any individual user
// Creating a firm creates its first FIRM_ADMIN user in the same transaction: a firm cannot
// exist without at least one admin.
@Controller
class AdminUserController {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(AdminUserController)

    private final UserRepository userRepository
    private final FirmRepository firmRepository
    private final PasswordEncoder passwordEncoder
    private final UserService userService
    private final EntityManager entityManager
    private final ChartOfAccountsSeeder chartOfAccountsSeeder

    AdminUserController(UserRepository userRepository,
                        FirmRepository firmRepository,
                        PasswordEncoder passwordEncoder,
                        UserService userService,
                        EntityManager entityManager,
                        ChartOfAccountsSeeder chartOfAccountsSeeder) {
        this.userRepository = userRepository
        this.firmRepository = firmRepository
        this.passwordEncoder = passwordEncoder
        this.userService = userService
        this.entityManager = entityManager
        this.chartOfAccountsSeeder = chartOfAccountsSeeder
    }

    // ---- Firms ----

    @GetMapping("/admin/firms")
    String list(Model model) {
        List<Firm> firms = firmRepository.findAllNotDeleted()
        Map<Long, List<User>> usersByFirm = [:].withDefault { [] }
        userRepository.findAllByOrderByUsernameAsc().each { u ->
            if (u.firmId != null) usersByFirm[u.firmId] << u
        }
        model.addAttribute("firms", firms)
        model.addAttribute("usersByFirm", usersByFirm)
        return "admin-firms"
    }

    @GetMapping("/admin/firms/new")
    String newForm(Model model) {
        model.addAttribute("form", new UserForm())
        return "admin-firm-form"
    }

    @PostMapping("/admin/firms")
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    String createFirm(@ModelAttribute("form") @Valid UserForm form,
                      BindingResult result,
                      RedirectAttributes redirectAttributes) {
        if (userRepository.existsByUsername(form.username)) {
            result.rejectValue("username", "duplicate", "Username already exists")
        }
        if (userRepository.findByUsernameIncludingDeleted(form.username).isPresent()) {
            result.rejectValue("username", "duplicate", "Username was previously used and cannot be reused")
        }
        if (result.hasErrors()) {
            return "admin-firm-form"
        }

        // 1) Firm row
        Firm firm = firmRepository.save(new Firm(name: form.firmName))

        // 2) First FIRM_ADMIN user attached to that firm
        User admin = userRepository.save(new User(
            username     : form.username,
            passwordHash : passwordEncoder.encode(form.password),
            role         : com.trading.app.security.Roles.FIRM_ADMIN,
            firmId       : firm.id,
            active       : true
        ))

        // 3) Default Cash in Hand account — native insert bypasses the @TenantId guard
        //    because the super-admin session has firmId=-1 and cannot stamp tenant rows
        //    through the entity layer.
        entityManager.createNativeQuery(
            'INSERT INTO ACCOUNT (FIRM_ID, NAME, TYPE, CATEGORY, OPENING_BALANCE, ACTIVE, DATE_CREATED, LAST_UPDATED, VERSION) ' +
            'VALUES (?1, ?2, ?3, ?9, ?4, ?5, ?6, ?7, ?8)')
            .setParameter(1, firm.id)
            .setParameter(2, "Cash in Hand")
            .setParameter(3, AccountType.CASH.name())
            .setParameter(9, com.trading.app.entity.account.AccountCategory.ASSET.name())   // reports skip accounts without one
            .setParameter(4, 0.0)
            .setParameter(5, true)
            .setParameter(6, new Date())
            .setParameter(7, new Date())
            .setParameter(8, 0L)
            .executeUpdate()
        entityManager.flush()

        // 4) Standard chart of accounts
        chartOfAccountsSeeder.seedForUser(firm.id)

        // 5) Internal "Walk-in Customer" party
        entityManager.createNativeQuery(
            'INSERT INTO PARTY (FIRM_ID, NAME, TYPE, CATEGORY, IS_WALK_IN, ' +
            'CURRENT_BALANCE, ADVANCE_RECEIVED, ADVANCE_GIVEN, OPENING_BALANCE, ' +
            'DATE_CREATED, LAST_UPDATED, VERSION) ' +
            'VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12)')
            .setParameter(1, firm.id)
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
            "Firm '${firm.name}' created with admin '${admin.username}'. Share username + password with them.")
        return "redirect:/admin/firms"
    }

    @PostMapping("/admin/firms/{id}/delete")
    @PreAuthorize("hasRole('ADMIN')")
    String deleteFirm(@PathVariable Long id, RedirectAttributes redirectAttributes) {
        try {
            def auth = SecurityContextHolder.getContext().getAuthentication()
            def currentUser = userRepository.findByUsername(auth.getName()).orElse(null)
            userService.deleteFirmAndAllData(id, currentUser?.id)
            redirectAttributes.addFlashAttribute("success", "Firm and all its data deleted.")
        } catch (IllegalArgumentException e) {
            redirectAttributes.addFlashAttribute("error", e.message)
        } catch (Exception e) {
            log.warn("Firm delete failed for firm {}: {}", id, e.message)
            redirectAttributes.addFlashAttribute("error", "Could not delete the firm. Please try again.")
        }
        return "redirect:/admin/firms"
    }

    @PostMapping("/admin/firms/{id}/activate")
    @PreAuthorize("hasRole('ADMIN')")
    String activateFirm(@PathVariable Long id, RedirectAttributes flash) {
        if (firmRepository.switchOn(id)) flash.addFlashAttribute("success", "Firm reactivated.")
        else flash.addFlashAttribute("error", "Firm not found")
        return "redirect:/admin/firms"
    }

    @PostMapping("/admin/firms/{id}/deactivate")
    @PreAuthorize("hasRole('ADMIN')")
    String deactivateFirm(@PathVariable Long id, RedirectAttributes flash) {
        def firm = firmRepository.findById(id).orElse(null)
        if (firm == null) {
            flash.addFlashAttribute("error", "Firm not found")
            return "redirect:/admin/firms"
        }
        firm.deletedAt = new Date()
        firmRepository.save(firm)
        flash.addFlashAttribute("success", "Firm deactivated.")
        return "redirect:/admin/firms"
    }

    // ---- Individual user password reset (admin path) ----

    @GetMapping("/admin/users/{id}/change-password")
    @PreAuthorize("hasRole('ADMIN')")
    String changePasswordForm(@PathVariable Long id, Model model, RedirectAttributes redirectAttributes) {
        def user = userRepository.findById(id).orElse(null)
        if (user == null) {
            redirectAttributes.addFlashAttribute("error", "User not found")
            return "redirect:/admin/firms"
        }
        if (userService.isCurrentUser(id)) return "redirect:/me/change-password"
        model.addAttribute("user", user)
        return "admin-change-password"
    }

    @PostMapping("/admin/users/{id}/change-password")
    @PreAuthorize("hasRole('ADMIN') or @userService.isCurrentUser(#id)")
    String changePassword(@PathVariable Long id,
                         @RequestParam String newPassword,
                         @RequestParam String confirmPassword,
                         RedirectAttributes redirectAttributes) {
        if (userService.isCurrentUser(id)) {
            redirectAttributes.addFlashAttribute("error", "Change your own password here")
            return "redirect:/me/change-password"
        }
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
        return "redirect:/admin/firms"
    }
}
