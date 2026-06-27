package com.trading.app.controller

import com.trading.app.entity.Party
import com.trading.app.service.PartyService
import com.trading.app.util.InputValidator
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.validation.BindingResult
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.mvc.support.RedirectAttributes
import jakarta.validation.Valid

import java.time.LocalDate

@Controller
@RequestMapping("/parties")
class PartyController {

    private static final Logger log = LoggerFactory.getLogger(PartyController.class)

    @Autowired PartyService        partyService
    @Autowired InputValidator      inputValidator

    @GetMapping
    String parties(Model model) {
        model.addAttribute("parties", partyService.getAllPartiesWithRefreshedBalances())
        return "parties"
    }

    @GetMapping("/new")
    String newPartyForm(Model model) {
        def party = new Party()
        party.openingBalanceDate = LocalDate.now()
        model.addAttribute("party", party)
        model.addAttribute("hasOpening", false)
        return "party-form"
    }

    @PostMapping
    String createParty(@Valid @ModelAttribute Party party, BindingResult bindingResult,
                       @RequestParam(required = false) String openingType,
                       @RequestParam(required = false) BigDecimal openingAmount,
                       RedirectAttributes redirectAttributes) {
        if (bindingResult.hasErrors()) {
            redirectAttributes.addFlashAttribute("error", "Validation failed: " + bindingResult.allErrors.collect { it.defaultMessage }.join(", "))
            return "redirect:/parties/new"
        }
        try {
            if (openingType && openingAmount != null && openingAmount > 0) {
                party.openingBalance = (openingType == "RECEIVED") ? openingAmount : openingAmount.negate()
            }
            inputValidator.validateParty(party)
            partyService.createParty(party)
            redirectAttributes.addFlashAttribute("success", "Party created successfully.")
        } catch (RuntimeException e) {
            log.error("Error creating party: {}", e.message)
            redirectAttributes.addFlashAttribute("error", e.message)
            return "redirect:/parties/new"
        } catch (Exception e) {
            log.error("Unexpected error creating party: ", e)
            redirectAttributes.addFlashAttribute("error", "An unexpected error occurred. Please try again.")
            return "redirect:/parties/new"
        }
        return "redirect:/parties"
    }

    @GetMapping("/{id}/edit")
    String editPartyForm(@PathVariable Long id, Model model) {
        model.addAttribute("party", partyService.getById(id))
        model.addAttribute("hasOpening", partyService.hasOpeningBalance(id))
        return "party-form"
    }

    @PostMapping("/{id}")
    String updateParty(@PathVariable Long id, @Valid @ModelAttribute Party partyDetails, BindingResult bindingResult,
                       RedirectAttributes redirectAttributes) {
        if (bindingResult.hasErrors()) {
            redirectAttributes.addFlashAttribute("error", "Validation failed: " + bindingResult.allErrors.collect { it.defaultMessage }.join(", "))
            return "redirect:/parties/${id}/edit"
        }
        try {
            inputValidator.validateId(id, "party")
            inputValidator.validateParty(partyDetails)
            partyService.updateParty(id, partyDetails)
            redirectAttributes.addFlashAttribute("success", "Party updated successfully.")
        } catch (RuntimeException e) {
            log.error("Error updating party {}: {}", id, e.message)
            redirectAttributes.addFlashAttribute("error", e.message)
            return "redirect:/parties/${id}/edit"
        } catch (Exception e) {
            log.error("Unexpected error updating party {}: ", id, e)
            redirectAttributes.addFlashAttribute("error", "An unexpected error occurred. Please try again.")
            return "redirect:/parties/${id}/edit"
        }
        return "redirect:/parties"
    }

    @GetMapping("/{id}/summary")
    String partySummary(@PathVariable Long id, Model model) {
        model.addAttribute("summary", partyService.getPartySummary(id))
        return "party-summary"
    }

    @GetMapping("/{id}/history")
    String partyHistory(@PathVariable Long id, Model model) {
        model.addAttribute("ledger", partyService.getPartyLedger(id))
        return "party-history"
    }
}
