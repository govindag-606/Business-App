package com.trading.app.controller

import com.trading.app.entity.party.Party
import com.trading.app.entity.party.PartyType
import com.trading.app.service.PartyService
import com.trading.app.util.InputValidator
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.validation.BindingResult
import org.springframework.web.bind.WebDataBinder
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.mvc.support.RedirectAttributes
import jakarta.validation.Valid

import java.time.LocalDate

@Controller
@RequestMapping("/parties")
class PartyController {

    private static final Logger log = LoggerFactory.getLogger(PartyController.class)
    private static final Map<PartyType, String> BILL_OF = [(PartyType.BUYER): 'SALE', (PartyType.SUPPLIER): 'PURCHASE']

    private final PartyService partyService
    private final InputValidator inputValidator

    PartyController(PartyService partyService, InputValidator inputValidator) {
        this.partyService = partyService
        this.inputValidator = inputValidator
    }

    // NEW-L (owner-approved 2026-12-30): whitelist request-bindable fields so the form
    // cannot overwrite firmId, id, version, timestamps or any derived state via
    // mass assignment. openingBalance stays off the list because it is signed and read
    // via its own @RequestParam.
    @InitBinder("party")
    void initPartyBinder(WebDataBinder binder) {
        binder.setAllowedFields(
            "name", "category", "type", "gstNumber", "phone",
            "contactPerson", "address", "openingBalanceDate", "maxTransactionAmount"
        )
    }

    @GetMapping
    String parties(Model model) {
        // The proprietor party is system-owned (auto-created from firm settings) — not listed.
        model.addAttribute("parties",
            partyService.getAllPartiesWithRefreshedBalances().findAll { it.type != PartyType.PROPRIETOR })
        return "parties"
    }

    @GetMapping("/new")
    String newPartyForm(Model model) {
        def party = new Party()
        party.category = com.trading.app.entity.party.PartyCategory.INDIVIDUAL
        party.type = com.trading.app.entity.party.PartyType.BUYER
        // maxTransactionAmount intentionally left NULL — user opts in to a cap explicitly.
        party.openingBalanceDate = LocalDate.now()
        model.addAttribute("party", party)
        model.addAttribute("hasOpening", false)
        return "party-form"
    }

    @PostMapping
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('FIRM_EDITOR')")
    String createParty(@Valid @ModelAttribute("party") Party party, BindingResult bindingResult,
                       @RequestParam(name = "openingBalance", required = false) BigDecimal openingBalance,
                       Model model, RedirectAttributes redirectAttributes) {
        model.addAttribute("openingBalanceInput", openingBalance)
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

        // Signed: positive = we owe them, negative = they owe us (PartyService.createOpeningAdvance).
        party.openingBalance = (openingBalance ?: 0.0G).setScale(2, java.math.RoundingMode.HALF_UP)
        inputValidator.validateParty(party)
        def saved = partyService.createParty(party)
        redirectAttributes.addFlashAttribute("success", "${saved.name} saved.".toString())
        redirectAttributes.addFlashAttribute("nextUrl", "/transactions/new?partyId=${saved.id}&type=${BILL_OF[saved.type] ?: ''}".toString())
        redirectAttributes.addFlashAttribute("nextText", "Write a bill")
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
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('FIRM_EDITOR')")
    String updateParty(@PathVariable("id") Long id, @Valid @ModelAttribute("party") Party partyDetails, BindingResult bindingResult,
                       @RequestParam(name = "openingBalance", required = false) BigDecimal openingBalance,
                       Model model, RedirectAttributes redirectAttributes) {
        if (bindingResult.hasErrors()) {
            model.addAttribute("error", "Validation failed: " + bindingResult.allErrors.collect { it.defaultMessage }.join(", "))
            model.addAttribute("party", partyDetails)
            model.addAttribute("hasOpening", partyService.hasOpeningBalance(id))
            model.addAttribute("openingBalanceAmount", partyService.getOpeningBalance(id))
            return "party-form"
        }

        // B2B (BUSINESS) parties must have GST number
        if (partyDetails.category?.toString() == "BUSINESS" && (!partyDetails.gstNumber || partyDetails.gstNumber.trim().isEmpty())) {
            model.addAttribute("error", "GST Number is required for business accounts (B2B).")
            model.addAttribute("party", partyDetails)
            model.addAttribute("hasOpening", partyService.hasOpeningBalance(id))
            model.addAttribute("openingBalanceAmount", partyService.getOpeningBalance(id))
            return "party-form"
        }

        inputValidator.validateId(id, "party")
        inputValidator.validateParty(partyDetails)
        partyDetails.openingBalance = openingBalance   // not on the edit form; PartyService refuses it with a clear message
        partyService.updateParty(id, partyDetails)
        redirectAttributes.addFlashAttribute("success", "Party saved.")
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
