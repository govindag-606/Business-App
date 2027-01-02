package com.trading.app.controller

import com.trading.app.dto.SubUserForm
import com.trading.app.repository.UserCapabilityRepository
import com.trading.app.repository.UserRepository
import com.trading.app.security.Capabilities
import com.trading.app.security.Roles
import com.trading.app.service.FirmUserService
import jakarta.validation.Valid
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.validation.BindingResult
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.mvc.support.RedirectAttributes

// FIRM_ADMIN manages users of their own firm. Path-based gating (CAP_MANAGE_USERS)
// is in SecurityConfig; FirmUserService enforces role and firm scope.
// Global ADMIN uses AdminFirmUsersController at /admin/firms/{firmId}/users.
@Controller
@RequestMapping("/firm/users")
class FirmUserController {

    private final FirmUserService firmUserService
    private final UserRepository userRepository
    private final UserCapabilityRepository userCapabilityRepository

    FirmUserController(FirmUserService firmUserService,
                       UserRepository userRepository,
                       UserCapabilityRepository userCapabilityRepository) {
        this.firmUserService = firmUserService
        this.userRepository = userRepository
        this.userCapabilityRepository = userCapabilityRepository
    }

    @GetMapping
    String list(Model model, RedirectAttributes flash) {
        def owner = currentOwner()
        if (owner == null) return denied(flash)
        model.addAttribute("users", firmUserService.listFor(owner, owner.firmId))
        model.addAttribute("allCapabilities", Capabilities.GRANTABLE)
        model.addAttribute("basePath", "/firm/users")
        model.addAttribute("backPath", "/")
        return "firm-users"
    }

    @GetMapping("/new")
    String newForm(Model model, RedirectAttributes flash) {
        def owner = currentOwner()
        if (owner == null) return denied(flash)
        model.addAttribute("form", new SubUserForm(role: Roles.FIRM_VIEWER))
        model.addAttribute("allCapabilities", Capabilities.GRANTABLE)
        model.addAttribute("grantedCapabilities", [] as Set)
        model.addAttribute("mode", "new")
        model.addAttribute("basePath", "/firm/users")
        return "firm-user-form"
    }

    @PostMapping
    String create(@ModelAttribute("form") @Valid SubUserForm form,
                  BindingResult result, Model model, RedirectAttributes flash) {
        def owner = currentOwner()
        if (owner == null) return denied(flash)
        if (result.hasErrors()) {
            model.addAttribute("allCapabilities", Capabilities.GRANTABLE)
            model.addAttribute("grantedCapabilities", (form.capabilities ?: []) as Set)
            model.addAttribute("mode", "new")
            model.addAttribute("basePath", "/firm/users")
            return "firm-user-form"
        }
        try {
            firmUserService.create(owner, owner.firmId, form.username, form.password, form.role, form.capabilities)
            flash.addFlashAttribute("success", "User '${form.username}' created.")
            return "redirect:/firm/users"
        } catch (IllegalArgumentException e) {
            flash.addFlashAttribute("error", e.message)
            return "redirect:/firm/users/new"
        }
    }

    @GetMapping("/{id}/edit")
    String editForm(@PathVariable Long id, Model model, RedirectAttributes flash) {
        def owner = currentOwner()
        if (owner == null) return denied(flash)
        def target = userRepository.findById(id).orElse(null)
        if (target == null || target.firmId != owner.firmId) {
            flash.addFlashAttribute("error", "User not found in your firm.")
            return "redirect:/firm/users"
        }
        Set<String> granted = userCapabilityRepository.findByUserId(id)*.capability as Set
        model.addAttribute("form", new SubUserForm(
            username: target.username, role: target.role, capabilities: granted as List))
        model.addAttribute("targetId", id)
        model.addAttribute("allCapabilities", Capabilities.GRANTABLE)
        model.addAttribute("grantedCapabilities", granted)
        model.addAttribute("mode", "edit")
        model.addAttribute("basePath", "/firm/users")
        return "firm-user-form"
    }

    @PostMapping("/{id}/update")
    String update(@PathVariable Long id,
                  @ModelAttribute("form") SubUserForm form,
                  RedirectAttributes flash) {
        def owner = currentOwner()
        if (owner == null) return denied(flash)
        try {
            firmUserService.update(owner, owner.firmId, id, form.role, form.capabilities)
            flash.addFlashAttribute("success", "User updated.")
        } catch (IllegalArgumentException | IllegalStateException e) {
            flash.addFlashAttribute("error", e.message)
        }
        return "redirect:/firm/users"
    }

    @PostMapping("/{id}/role")
    String changeRole(@PathVariable Long id,
                      @RequestParam String role,
                      RedirectAttributes flash) {
        def owner = currentOwner()
        if (owner == null) return denied(flash)
        try {
            firmUserService.changeRole(owner, owner.firmId, id, role)
            flash.addFlashAttribute("success", "Access level updated.")
        } catch (IllegalArgumentException | IllegalStateException e) {
            flash.addFlashAttribute("error", e.message)
        }
        return "redirect:/firm/users"
    }

    @PostMapping("/{id}/deactivate")
    String deactivate(@PathVariable Long id, RedirectAttributes flash) {
        return setActive(id, false, flash)
    }

    @PostMapping("/{id}/activate")
    String activate(@PathVariable Long id, RedirectAttributes flash) {
        return setActive(id, true, flash)
    }

    @PostMapping("/{id}/reset-password")
    String resetPassword(@PathVariable Long id,
                         @RequestParam String newPassword,
                         RedirectAttributes flash) {
        def owner = currentOwner()
        if (owner == null) return denied(flash)
        try {
            firmUserService.resetPassword(owner, owner.firmId, id, newPassword)
            flash.addFlashAttribute("success", "Password reset. Share it with the user; they will be asked to change it on next login.")
        } catch (IllegalArgumentException | IllegalStateException e) {
            flash.addFlashAttribute("error", e.message)
        }
        return "redirect:/firm/users"
    }

    @PostMapping("/{id}/delete")
    String delete(@PathVariable Long id, RedirectAttributes flash) {
        def owner = currentOwner()
        if (owner == null) return denied(flash)
        try {
            firmUserService.softDelete(owner, owner.firmId, id)
            flash.addFlashAttribute("success", "User removed.")
        } catch (IllegalArgumentException | IllegalStateException e) {
            flash.addFlashAttribute("error", e.message)
        }
        return "redirect:/firm/users"
    }

    // ---- helpers ----

    private String setActive(Long id, boolean active, RedirectAttributes flash) {
        def owner = currentOwner()
        if (owner == null) return denied(flash)
        try {
            firmUserService.setActive(owner, owner.firmId, id, active)
            flash.addFlashAttribute("success", active ? "User reactivated." : "User deactivated.")
        } catch (IllegalArgumentException | IllegalStateException e) {
            flash.addFlashAttribute("error", e.message)
        }
        return "redirect:/firm/users"
    }

    // currentOwner — any active FIRM_ADMIN of a firm.
    private com.trading.app.entity.User currentOwner() {
        def auth = SecurityContextHolder.getContext().getAuthentication()
        if (auth == null) return null
        def user = userRepository.findByUsername(auth.getName()).orElse(null)
        if (user == null ||
            user.role != Roles.FIRM_ADMIN ||
            user.firmId == null) return null
        return user
    }

    private static String denied(RedirectAttributes flash) {
        flash.addFlashAttribute("error", "Only a firm admin can manage firm users.")
        return "redirect:/"
    }
}
