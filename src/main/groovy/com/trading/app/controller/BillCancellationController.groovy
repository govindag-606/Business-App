package com.trading.app.controller

import com.trading.app.service.BillCancellationService
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.stereotype.Controller
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.servlet.mvc.support.RedirectAttributes

@Controller
class BillCancellationController {

    private final BillCancellationService cancellationService

    BillCancellationController(BillCancellationService cancellationService) {
        this.cancellationService = cancellationService
    }

    // A refusal is shown by GlobalExceptionHandler, like for every other bill action.
    @PostMapping("/transactions/{id}/cancel")
    @PreAuthorize("hasRole('FIRM_ADMIN')")
    String cancel(@PathVariable("id") Long id, RedirectAttributes redirectAttributes) {
        cancellationService.cancel(id)
        redirectAttributes.addFlashAttribute("success", "Bill cancelled. It keeps its number and no longer counts in your sales, purchases, stock or balances.")
        return "redirect:/transactions/${id}/edit"
    }
}
