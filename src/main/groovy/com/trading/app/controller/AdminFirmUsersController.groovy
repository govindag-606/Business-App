package com.trading.app.controller

import com.trading.app.dto.SubUserForm
import com.trading.app.entity.Firm
import com.trading.app.entity.User
import com.trading.app.repository.FirmRepository
import com.trading.app.repository.UserCapabilityRepository
import com.trading.app.repository.UserRepository
import com.trading.app.security.Capabilities
import com.trading.app.security.Roles
import com.trading.app.service.FirmUserService
import jakarta.validation.Valid
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.validation.BindingResult
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.mvc.support.RedirectAttributes

// Global ADMIN screens for managing any firm's users, without having to log in
// as one of its FIRM_ADMINs. Same templates (firm-users, firm-user-form) are
// reused — the controller just varies the basePath/backPath so form actions
// point back here.
@Controller
@RequestMapping("/admin/firms/{firmId}/users")
@PreAuthorize("hasRole('ADMIN')")
class AdminFirmUsersController {

    private final FirmUserService firmUserService
    private final UserRepository userRepository
    private final UserCapabilityRepository userCapabilityRepository
    private final FirmRepository firmRepository

    AdminFirmUsersController(FirmUserService firmUserService,
                             UserRepository userRepository,
                             UserCapabilityRepository userCapabilityRepository,
                             FirmRepository firmRepository) {
        this.firmUserService = firmUserService
        this.userRepository = userRepository
        this.userCapabilityRepository = userCapabilityRepository
        this.firmRepository = firmRepository
    }

    @GetMapping
    String list(@PathVariable Long firmId, Model model, RedirectAttributes flash) {
        def ctx = context(firmId, flash)
        if (ctx == null) return "redirect:/admin/firms"
        model.addAttribute("users", firmUserService.listFor(ctx.actor, firmId))
        model.addAttribute("allCapabilities", Capabilities.GRANTABLE)
        model.addAttribute("firm", ctx.firm)
        model.addAttribute("basePath", basePath(firmId))
        model.addAttribute("backPath", "/admin/firms")
        return "firm-users"
    }

    @GetMapping("/new")
    String newForm(@PathVariable Long firmId, Model model, RedirectAttributes flash) {
        def ctx = context(firmId, flash)
        if (ctx == null) return "redirect:/admin/firms"
        model.addAttribute("form", new SubUserForm(role: Roles.FIRM_VIEWER))
        model.addAttribute("allCapabilities", Capabilities.GRANTABLE)
        model.addAttribute("grantedCapabilities", [] as Set)
        model.addAttribute("mode", "new")
        model.addAttribute("firm", ctx.firm)
        model.addAttribute("basePath", basePath(firmId))
        return "firm-user-form"
    }

    @PostMapping
    String create(@PathVariable Long firmId,
                  @ModelAttribute("form") @Valid SubUserForm form,
                  BindingResult result, Model model, RedirectAttributes flash) {
        def ctx = context(firmId, flash)
        if (ctx == null) return "redirect:/admin/firms"
        if (result.hasErrors()) {
            model.addAttribute("allCapabilities", Capabilities.GRANTABLE)
            model.addAttribute("grantedCapabilities", (form.capabilities ?: []) as Set)
            model.addAttribute("mode", "new")
            model.addAttribute("firm", ctx.firm)
            model.addAttribute("basePath", basePath(firmId))
            return "firm-user-form"
        }
        try {
            firmUserService.create(ctx.actor, firmId, form.username, form.password, form.role, form.capabilities)
            flash.addFlashAttribute("success", "User '${form.username}' created.")
            return "redirect:${basePath(firmId)}"
        } catch (IllegalArgumentException e) {
            flash.addFlashAttribute("error", e.message)
            return "redirect:${basePath(firmId)}/new"
        }
    }

    @GetMapping("/{id}/edit")
    String editForm(@PathVariable Long firmId, @PathVariable Long id, Model model, RedirectAttributes flash) {
        def ctx = context(firmId, flash)
        if (ctx == null) return "redirect:/admin/firms"
        def target = userRepository.findById(id).orElse(null)
        if (target == null || target.firmId != firmId) {
            flash.addFlashAttribute("error", "User not found in this firm.")
            return "redirect:${basePath(firmId)}"
        }
        Set<String> granted = userCapabilityRepository.findByUserId(id)*.capability as Set
        model.addAttribute("form", new SubUserForm(
            username: target.username, role: target.role, capabilities: granted as List))
        model.addAttribute("targetId", id)
        model.addAttribute("allCapabilities", Capabilities.GRANTABLE)
        model.addAttribute("grantedCapabilities", granted)
        model.addAttribute("mode", "edit")
        model.addAttribute("firm", ctx.firm)
        model.addAttribute("basePath", basePath(firmId))
        return "firm-user-form"
    }

    @PostMapping("/{id}/update")
    String update(@PathVariable Long firmId, @PathVariable Long id,
                  @ModelAttribute("form") SubUserForm form,
                  RedirectAttributes flash) {
        def ctx = context(firmId, flash)
        if (ctx == null) return "redirect:/admin/firms"
        try {
            firmUserService.update(ctx.actor, firmId, id, form.role, form.capabilities)
            flash.addFlashAttribute("success", "User updated.")
        } catch (IllegalArgumentException | IllegalStateException e) {
            flash.addFlashAttribute("error", e.message)
        }
        return "redirect:${basePath(firmId)}"
    }

    @PostMapping("/{id}/role")
    String changeRole(@PathVariable Long firmId, @PathVariable Long id,
                      @RequestParam String role,
                      RedirectAttributes flash) {
        def ctx = context(firmId, flash)
        if (ctx == null) return "redirect:/admin/firms"
        try {
            firmUserService.changeRole(ctx.actor, firmId, id, role)
            flash.addFlashAttribute("success", "Access level updated.")
        } catch (IllegalArgumentException | IllegalStateException e) {
            flash.addFlashAttribute("error", e.message)
        }
        return "redirect:${basePath(firmId)}"
    }

    @PostMapping("/{id}/deactivate")
    String deactivate(@PathVariable Long firmId, @PathVariable Long id, RedirectAttributes flash) {
        return setActive(firmId, id, false, flash)
    }

    @PostMapping("/{id}/activate")
    String activate(@PathVariable Long firmId, @PathVariable Long id, RedirectAttributes flash) {
        return setActive(firmId, id, true, flash)
    }

    @PostMapping("/{id}/reset-password")
    String resetPassword(@PathVariable Long firmId, @PathVariable Long id,
                         @RequestParam String newPassword,
                         RedirectAttributes flash) {
        def ctx = context(firmId, flash)
        if (ctx == null) return "redirect:/admin/firms"
        try {
            firmUserService.resetPassword(ctx.actor, firmId, id, newPassword)
            flash.addFlashAttribute("success", "Password reset. Share it with the user; they will be asked to change it on next login.")
        } catch (IllegalArgumentException | IllegalStateException e) {
            flash.addFlashAttribute("error", e.message)
        }
        return "redirect:${basePath(firmId)}"
    }

    @PostMapping("/{id}/delete")
    String delete(@PathVariable Long firmId, @PathVariable Long id, RedirectAttributes flash) {
        def ctx = context(firmId, flash)
        if (ctx == null) return "redirect:/admin/firms"
        try {
            firmUserService.softDelete(ctx.actor, firmId, id)
            flash.addFlashAttribute("success", "User removed.")
        } catch (IllegalArgumentException | IllegalStateException e) {
            flash.addFlashAttribute("error", e.message)
        }
        return "redirect:${basePath(firmId)}"
    }

    // ---- helpers ----

    private String setActive(Long firmId, Long id, boolean active, RedirectAttributes flash) {
        def ctx = context(firmId, flash)
        if (ctx == null) return "redirect:/admin/firms"
        try {
            firmUserService.setActive(ctx.actor, firmId, id, active)
            flash.addFlashAttribute("success", active ? "User reactivated." : "User deactivated.")
        } catch (IllegalArgumentException | IllegalStateException e) {
            flash.addFlashAttribute("error", e.message)
        }
        return "redirect:${basePath(firmId)}"
    }

    private Map context(Long firmId, RedirectAttributes flash) {
        Firm firm = firmRepository.findById(firmId).orElse(null)
        if (firm == null) {
            flash.addFlashAttribute("error", "Firm not found.")
            return null
        }
        def auth = SecurityContextHolder.getContext().getAuthentication()
        User actor = auth == null ? null : userRepository.findByUsername(auth.getName()).orElse(null)
        if (actor == null || actor.role != Roles.ADMIN) {
            flash.addFlashAttribute("error", "Only the global admin can use this screen.")
            return null
        }
        return [actor: actor, firm: firm]
    }

    private static String basePath(Long firmId) {
        "/admin/firms/${firmId}/users"
    }
}
