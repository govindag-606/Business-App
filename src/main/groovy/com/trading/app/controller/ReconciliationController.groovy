package com.trading.app.controller

import com.trading.app.entity.*
import com.trading.app.service.ReconciliationService
import com.trading.app.service.TransactionService
import com.trading.app.util.InputValidator
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.mvc.support.RedirectAttributes
import org.springframework.web.multipart.MultipartFile
import java.time.LocalDate
import java.time.format.DateTimeFormatter

@Controller
@RequestMapping("/reconciliation")
class ReconciliationController {

    private static final Logger log = LoggerFactory.getLogger(ReconciliationController.class)

    @Autowired ReconciliationService reconciliationService
    @Autowired TransactionService transactionService
    @Autowired InputValidator inputValidator

    @GetMapping
    String reconciliation(Model model, @RequestParam(required = false) String status) {
        List<TransactionReconciliation> recs
        if ("matched".equals(status)) {
            recs = reconciliationService.getMatchedReconciliations()
        } else if ("unmatched".equals(status)) {
            recs = reconciliationService.getUnmatchedReconciliations()
        } else {
            recs = reconciliationService.getPendingReconciliations()
        }

        model.addAttribute("reconciliations", recs)
        model.addAttribute("stats", reconciliationService.getReconciliationStats())
        model.addAttribute("filterStatus", status)
        return "reconciliation"
    }

    @GetMapping("/import")
    String importForm(Model model) {
        return "reconciliation-import"
    }

    @PostMapping("/import")
    String importBankStatement(@RequestParam MultipartFile file, RedirectAttributes redirectAttributes) {
        try {
            if (file.isEmpty()) throw new RuntimeException("File is empty")

            List<Map<String, String>> rows = parseCsv(new String(file.bytes))
            int created = 0

            rows.each { row ->
                try {
                    BigDecimal amount = new BigDecimal(row.amount ?: "0")
                    LocalDate date = LocalDate.parse(row.date ?: LocalDate.now().toString(), DateTimeFormatter.ISO_DATE)

                    // Find transactions matching amount + date (lazy heuristic)
                    def txns = transactionService.getAllTransactions()
                        .findAll { it.amount == amount && it.transactionDate.toLocalDate().isEqual(date) }

                    txns.each { txn ->
                        reconciliationService.createPendingReconciliation(txn, amount, date)
                        created++
                    }
                } catch (Exception e) {
                    log.warn("Skipping row due to parse error: {}", e.message)
                }
            }

            redirectAttributes.addFlashAttribute("success", "Imported $created transactions for reconciliation")
            reconciliationService.autoMatchReconciliations()
        } catch (Exception e) {
            log.error("Error importing bank statement: {}", e.message)
            redirectAttributes.addFlashAttribute("error", "Import failed: ${e.message}")
        }
        return "redirect:/reconciliation"
    }

    @PostMapping("/{id}/match")
    String matchReconciliation(@PathVariable Long id, @RequestParam Long paymentId, RedirectAttributes redirectAttributes) {
        try {
            inputValidator.validateId(id, "reconciliation")
            inputValidator.validateId(paymentId, "payment")
            reconciliationService.manualMatch(id, paymentId)
            redirectAttributes.addFlashAttribute("success", "Reconciliation matched successfully")
        } catch (Exception e) {
            log.error("Error matching reconciliation: {}", e.message)
            redirectAttributes.addFlashAttribute("error", e.message)
        }
        return "redirect:/reconciliation"
    }

    @PostMapping("/{id}/unmatched")
    String markUnmatched(@PathVariable Long id, @RequestParam String reason, RedirectAttributes redirectAttributes) {
        try {
            inputValidator.validateId(id, "reconciliation")
            reconciliationService.markUnmatched(id, reason)
            redirectAttributes.addFlashAttribute("success", "Marked as unmatched")
        } catch (Exception e) {
            log.error("Error marking unmatched: {}", e.message)
            redirectAttributes.addFlashAttribute("error", e.message)
        }
        return "redirect:/reconciliation"
    }

    @PostMapping("/{id}/override")
    String overrideReconciliation(@PathVariable Long id, @RequestParam String reason, RedirectAttributes redirectAttributes) {
        try {
            inputValidator.validateId(id, "reconciliation")
            reconciliationService.manualOverride(id, reason)
            redirectAttributes.addFlashAttribute("success", "Reconciliation overridden")
        } catch (Exception e) {
            log.error("Error overriding reconciliation: {}", e.message)
            redirectAttributes.addFlashAttribute("error", e.message)
        }
        return "redirect:/reconciliation"
    }

    // ─── PRIVATE ─────────────────────────────────────────────────

    private List<Map<String, String>> parseCsv(String content) {
        List<String> lines = content.split("\n")
        if (lines.isEmpty()) return []

        List<String> headers = lines[0].split(",").collect { it.trim().toLowerCase() }
        return lines.drop(1).collect { line ->
            List<String> values = line.split(",").collect { it.trim() }
            headers.indexed().collectEntries { i, h -> [h, values[i] ?: ""] }
        }
    }
}
