package com.trading.app.controller

import com.trading.app.entity.account.AccountType
import com.trading.app.repository.AccountRepository
import com.trading.app.service.FinancialYearService
import com.trading.app.service.FirmSettingsService
import com.trading.app.util.InputValidator
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.mvc.support.RedirectAttributes

import java.time.LocalDate

@Controller
@RequestMapping("/settings")
class SettingsController {

    private static final Logger log = LoggerFactory.getLogger(SettingsController.class)

    private final FirmSettingsService firmSettingsService
    private final InputValidator inputValidator
    private final AccountRepository accountRepository
    private final FinancialYearService financialYearService

    SettingsController(FirmSettingsService firmSettingsService, InputValidator inputValidator,
                       AccountRepository accountRepository, FinancialYearService financialYearService) {
        this.firmSettingsService = firmSettingsService
        this.inputValidator = inputValidator
        this.accountRepository = accountRepository
        this.financialYearService = financialYearService
    }

    @GetMapping
    String firmSettings(Model model) {
        model.addAttribute("settings", firmSettingsService.getSettings())
        model.addAttribute("bankAccounts", accountRepository.findByTypeAndActiveTrueOrderByAccountHolderNameAsc(AccountType.BANK))
        model.addAttribute("closedYears", financialYearService.getClosedFinancialYears())
        model.addAttribute("closableYears", financialYearService.getClosableFinancialYears())
        return "firm-settings-form"
    }

    // Locks every transaction, expense and income row of the year and posts the closing journals
    // (profit or loss into Capital, Drawings into Capital). FinancialYearService validates the
    // format, that the year has ended, is not closed already, and that the caller is a FIRM user.
    @PostMapping("/close-fy")
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('FIRM_ADMIN')")
    String closeFinancialYear(@RequestParam("financialYear") String financialYear, RedirectAttributes redirectAttributes) {
        try {
            financialYearService.closeFinancialYear(financialYear?.trim() ?: "")
            redirectAttributes.addFlashAttribute("success", "Financial year ${financialYear} closed. Its entries are now locked.".toString())
        } catch (IllegalArgumentException | IllegalStateException e) {
            log.warn("Closing financial year {} failed: {}", financialYear, e.message)
            redirectAttributes.addFlashAttribute("error", e.message)
        }
        return "redirect:/settings"
    }

    // Simple optional text fields bound from the form; validated for length only.
    private static final Map<String, Integer> TEXT_FIELDS = [
        address: 500, state: 255, stateCode: 2, phone: 20, email: 255,
        fssaiNumber: 14, invoiceNotes: 1000, invoiceTerms: 2000
    ]

    @PostMapping
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('FIRM_ADMIN')")
    String saveFirmSettings(@RequestParam("firmName") String firmName,
                            @RequestParam(name = "ownerName", required = false) String ownerName,
                            @RequestParam(name = "gstNumber", required = false) String gstNumber,
                            @RequestParam(name = "overdueThresholdDays", required = false) String overdueThresholdDays,
                            @RequestParam(name = "defaultBankAccountId", required = false) String defaultBankAccountId,
                            @RequestParam Map<String, String> allParams,
                            RedirectAttributes redirectAttributes) {
        try {
            inputValidator.validateRequired(firmName, "Firm name")
            inputValidator.validateStringLength(firmName, "Firm name", 255)
            inputValidator.validateStringLength(ownerName, "Owner name", 255)

            def settings = firmSettingsService.getSettings()
            settings.firmName           = firmName
            settings.ownerName          = ownerName ?: ""
            // Informational only: the FY is fixed at 1 April – 31 March (util/FinancialYears).
            settings.financialYearStart = com.trading.app.util.FinancialYears.startOf(LocalDate.now())
            settings.gstNumber          = inputValidator.validateGstin(gstNumber)

            // Parse and validate overdueThresholdDays (1-365)
            if (overdueThresholdDays) {
                try {
                    int threshold = Integer.parseInt(overdueThresholdDays)
                    if (threshold < 1 || threshold > 365)
                        throw new NumberFormatException("Out of range")
                    settings.overdueThresholdDays = threshold
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("Overdue threshold must be a number between 1 and 365 days")
                }
            }

            TEXT_FIELDS.each { field, maxLen ->
                def value = allParams[field]?.trim() ?: null
                inputValidator.validateStringLength(value, field, maxLen)
                settings[field] = value
            }

            // Default bank account: must exist, be active, and be BANK type. Blank = clear.
            if (defaultBankAccountId?.trim()) {
                Long bankId
                try { bankId = Long.parseLong(defaultBankAccountId.trim()) }
                catch (NumberFormatException ignored) { throw new IllegalArgumentException("Invalid bank account selection") }
                def acc = accountRepository.findById(bankId).orElseThrow {
                    new IllegalArgumentException("Selected bank account no longer exists")
                }
                if (acc.type != AccountType.BANK || acc.active == false) {
                    throw new IllegalArgumentException("Selected account is not an active bank account")
                }
                settings.defaultBankAccountId = bankId
            } else {
                settings.defaultBankAccountId = null
            }

            firmSettingsService.saveSettings(settings)
            redirectAttributes.addFlashAttribute("success", "Settings saved successfully.")
        } catch (com.trading.app.exception.DomainException | IllegalArgumentException | IllegalStateException e) {
            log.warn("Firm settings rejected: {}", e.message)
            redirectAttributes.addFlashAttribute("error", e.message)
        } catch (Exception e) {
            log.error("Unexpected error saving firm settings: ", e)
            redirectAttributes.addFlashAttribute("error", "An unexpected error occurred. Please try again.")
        }
        return "redirect:/settings"
    }
}
