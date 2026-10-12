package com.trading.app.controller

import com.trading.app.entity.party.Party
import com.trading.app.service.PartyService
import com.trading.app.util.InputValidator
import org.slf4j.Logger
import org.slf4j.LoggerFactory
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

    private final PartyService partyService
    private final InputValidator inputValidator

    PartyController(PartyService partyService, InputValidator inputValidator) {
        this.partyService = partyService
        this.inputValidator = inputValidator
    }

    @GetMapping
    String parties(Model model) {
        model.addAttribute("parties", partyService.getAllPartiesWithRefreshedBalances())
        return "parties"
    }

    @GetMapping("/new")
    String newPartyForm(Model model) {
        def party = new Party()
        party.category = com.trading.app.entity.party.PartyCategory.BUSINESS
        party.type = com.trading.app.entity.party.PartyType.BUYER
        party.maxTransactionAmount = 200000.0G
        party.openingBalanceDate = LocalDate.now()
        model.addAttribute("party", party)
        model.addAttribute("hasOpening", false)
        model.addAttribute("defaultOpeningType", "PAID")
        return "party-form"
    }

    @PostMapping
    String createParty(@Valid @ModelAttribute("party") Party party, BindingResult bindingResult,
                       @RequestParam(name = "openingType", required = false) String openingType,
                       @RequestParam(name = "openingAmount", required = false) BigDecimal openingAmount,
                       Model model, RedirectAttributes redirectAttributes) {
        if (bindingResult.hasErrors()) {
            model.addAttribute("error", "Validation failed: " + bindingResult.allErrors.collect { it.defaultMessage }.join(", "))
            model.addAttribute("party", party)
            return "party-form"
        }

        // B2B (BUSINESS) parties must have GST number
        if (party.category?.toString() == "BUSINESS" && (!party.gstNumber || party.gstNumber.trim().isEmpty())) {
            model.addAttribute("error", "GST Number is required for business accounts (B2B).")
            model.addAttribute("party", party)
            return "party-form"
        }

        if (openingType && openingAmount != null && openingAmount > 0) {
            party.openingBalance = (openingType == "RECEIVED") ? openingAmount : openingAmount.negate()
        }
        inputValidator.validateParty(party)
        partyService.createParty(party)
        redirectAttributes.addFlashAttribute("success", "Party created successfully.")
        return "redirect:/parties"
    }

    @GetMapping("/{id}/edit")
    String editPartyForm(@PathVariable("id") Long id, Model model) {
        model.addAttribute("party", partyService.getById(id))
        model.addAttribute("hasOpening", partyService.hasOpeningBalance(id))
        model.addAttribute("openingBalanceAmount", partyService.getOpeningBalance(id))
        return "party-form"
    }

    @PostMapping("/{id}")
    String updateParty(@PathVariable("id") Long id, @Valid @ModelAttribute("partyDetails") Party partyDetails, BindingResult bindingResult,
                       Model model, RedirectAttributes redirectAttributes) {
        if (bindingResult.hasErrors()) {
            model.addAttribute("error", "Validation failed: " + bindingResult.allErrors.collect { it.defaultMessage }.join(", "))
            model.addAttribute("party", partyDetails)
            model.addAttribute("hasOpening", partyService.hasOpeningBalance(id))
            return "party-form"
        }

        // B2B (BUSINESS) parties must have GST number
        if (partyDetails.category?.toString() == "BUSINESS" && (!partyDetails.gstNumber || partyDetails.gstNumber.trim().isEmpty())) {
            model.addAttribute("error", "GST Number is required for business accounts (B2B).")
            model.addAttribute("party", partyDetails)
            model.addAttribute("hasOpening", partyService.hasOpeningBalance(id))
            return "party-form"
        }

        inputValidator.validateId(id, "party")
        inputValidator.validateParty(partyDetails)
        partyService.updateParty(id, partyDetails)
        redirectAttributes.addFlashAttribute("success", "Party updated successfully.")
        return "redirect:/parties"
    }

    @GetMapping("/{id}/summary")
    String partySummary(@PathVariable("id") Long id, Model model) {
        model.addAttribute("summary", partyService.getPartySummary(id))
        return "party-summary"
    }

    @GetMapping("/{id}/history")
    String partyHistory(@PathVariable("id") Long id, Model model) {
        model.addAttribute("ledger", partyService.getPartyLedger(id))
        return "party-history"
    }
}
