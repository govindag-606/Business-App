package com.trading.app.controller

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

    SettingsController(FirmSettingsService firmSettingsService, InputValidator inputValidator) {
        this.firmSettingsService = firmSettingsService
        this.inputValidator = inputValidator
    }

    @GetMapping
    String firmSettings(Model model) {
        model.addAttribute("settings", firmSettingsService.getSettings())
        return "firm-settings-form"
    }

    @PostMapping
    String saveFirmSettings(@RequestParam("firmName") String firmName,
                            @RequestParam(name = "ownerName", required = false) String ownerName,
                            @RequestParam(name = "financialYearStart", required = false) String financialYearStart,
                            RedirectAttributes redirectAttributes) {
        try {
            inputValidator.validateRequired(firmName, "Firm name")
            inputValidator.validateStringLength(firmName, "Firm name", 255)
            inputValidator.validateStringLength(ownerName, "Owner name", 255)

            LocalDate financialYear = financialYearStart ? inputValidator.validateLocalDate(financialYearStart) : LocalDate.now().withMonth(4).withDayOfMonth(1)

            def settings = firmSettingsService.getSettings()
            settings.firmName           = firmName
            settings.ownerName          = ownerName ?: ""
            settings.financialYearStart = financialYear
            firmSettingsService.saveSettings(settings)
            redirectAttributes.addFlashAttribute("success", "Settings saved successfully.")
        } catch (RuntimeException e) {
            log.error("Error saving firm settings: {}", e.message)
            redirectAttributes.addFlashAttribute("error", e.message)
        } catch (Exception e) {
            log.error("Unexpected error saving firm settings: ", e)
            redirectAttributes.addFlashAttribute("error", "An unexpected error occurred. Please try again.")
        }
        return "redirect:/settings"
    }
}
