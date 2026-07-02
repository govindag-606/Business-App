package com.trading.app.controller

import com.trading.app.repository.DeadLetterRepository
import com.trading.app.service.DeadLetterService
import com.trading.app.security.TenantContext
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.mvc.support.RedirectAttributes

@Controller
@RequestMapping("/admin/dead-letters")
class DeadLetterController {

    @Autowired DeadLetterRepository deadLetterRepository
    @Autowired DeadLetterService deadLetterService

    @GetMapping
    @PreAuthorize("hasRole('ADMIN')")
    String list(Model model) {
        def tenantId = TenantContext.getUserId()
        def deadLetters = deadLetterRepository.findPendingByTenant(tenantId ?: -1L)

        model.addAttribute("deadLetters", deadLetters)
        model.addAttribute("pendingCount", deadLetters.size())
        return "admin-dead-letters"
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    String view(@PathVariable Long id, Model model, RedirectAttributes redirectAttributes) {
        def deadLetter = deadLetterRepository.findById(id).orElse(null)
        if (deadLetter == null) {
            redirectAttributes.addFlashAttribute("error", "Dead letter not found")
            return "redirect:/admin/dead-letters"
        }

        model.addAttribute("deadLetter", deadLetter)
        return "admin-dead-letter-detail"
    }

    @PostMapping("/{id}/retry")
    @PreAuthorize("hasRole('ADMIN')")
    String retry(@PathVariable Long id, RedirectAttributes redirectAttributes) {
        try {
            deadLetterService.retryDeadLetter(id)
            redirectAttributes.addFlashAttribute("success",
                "Dead letter #$id marked for retry. Check logs for progress.")
        } catch (Exception e) {
            redirectAttributes.addFlashAttribute("error",
                "Failed to retry dead letter: ${e.message}")
        }
        return "redirect:/admin/dead-letters/$id"
    }

    @PostMapping("/{id}/resolve")
    @PreAuthorize("hasRole('ADMIN')")
    String resolve(@PathVariable Long id, RedirectAttributes redirectAttributes) {
        try {
            deadLetterService.markAsResolved(id)
            redirectAttributes.addFlashAttribute("success",
                "Dead letter #$id marked as resolved.")
        } catch (Exception e) {
            redirectAttributes.addFlashAttribute("error",
                "Failed to resolve dead letter: ${e.message}")
        }
        return "redirect:/admin/dead-letters"
    }

    @GetMapping("/by-event/{eventType}")
    @PreAuthorize("hasRole('ADMIN')")
    String byEventType(@PathVariable String eventType, Model model) {
        def deadLetters = deadLetterRepository.findByEventType(eventType)
        model.addAttribute("deadLetters", deadLetters)
        model.addAttribute("eventType", eventType)
        return "admin-dead-letters"
    }

    @GetMapping("/by-listener/{listenerName}")
    @PreAuthorize("hasRole('ADMIN')")
    String byListenerName(@PathVariable String listenerName, Model model) {
        def deadLetters = deadLetterRepository.findByListenerName(listenerName)
        model.addAttribute("deadLetters", deadLetters)
        model.addAttribute("listenerName", listenerName)
        return "admin-dead-letters"
    }
}
