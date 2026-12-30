package com.trading.app.controller

import com.trading.app.service.AccountService
import com.trading.app.service.GstRemittanceService
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.mvc.support.RedirectAttributes

import java.time.LocalDate
import java.time.YearMonth

@Controller
@RequestMapping("/gst-remittance")
class GstRemittanceController {

    private final GstRemittanceService gstRemittanceService
    private final AccountService accountService

    GstRemittanceController(GstRemittanceService gstRemittanceService, AccountService accountService) {
        this.gstRemittanceService = gstRemittanceService
        this.accountService = accountService
    }

    @GetMapping
    String form(Model model) {
        def bal = gstRemittanceService.getBalances()
        model.addAttribute("outputBalance", bal.output)
        model.addAttribute("inputBalance",  bal.input)
        model.addAttribute("defaultPeriod", YearMonth.now().minusMonths(1).toString())  // last completed month
        model.addAttribute("bankAccounts",  accountService.getAssetAccounts())
        return "gst-remittance-form"
    }

    @PostMapping
    String submit(@RequestParam String period,
                  @RequestParam BigDecimal outputToClear,
                  @RequestParam(required = false, defaultValue = "0") BigDecimal inputToUse,
                  @RequestParam(required = false, defaultValue = "0") BigDecimal cashPaid,
                  @RequestParam(required = false) Long bankAccountId,
                  @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate paymentDate,
                  @RequestParam(required = false) String remarks,
                  RedirectAttributes redirect) {
        try {
            YearMonth ym = YearMonth.parse(period)
            gstRemittanceService.postRemittance(ym, outputToClear, inputToUse, cashPaid, bankAccountId, paymentDate, remarks)
            redirect.addFlashAttribute("success",
                "GST remittance for ${ym} recorded (ITC ₹${inputToUse ?: 0} + cash ₹${cashPaid ?: 0}).")
        } catch (Exception e) {
            redirect.addFlashAttribute("error", e.message)
        }
        return "redirect:/gst-remittance"
    }
}
