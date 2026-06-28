package com.trading.app.controller

import com.trading.app.entity.*
import com.trading.app.service.ReconciliationService
import com.trading.app.service.TransactionService
import com.trading.app.util.InputValidator
import org.apache.commons.csv.CSVFormat
import org.apache.commons.csv.CSVParser
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.mvc.support.RedirectAttributes
import org.springframework.web.multipart.MultipartFile
import java.io.StringReader
import java.time.LocalDate
import java.time.format.DateTimeFormatter

@Controller
@RequestMapping("/reconciliation")
class ReconciliationController {

    private static final Logger log = LoggerFactory.getLogger(ReconciliationController.class)

    @Autowired ReconciliationService reconciliationService
    @Autowired TransactionService transactionService
    @Autowired InputValidator inputValidator
    @Autowired com.trading.app.repository.TransactionRepository transactionRepository
    @Autowired com.trading.app.repository.TransactionReconciliationRepository reconciliationRepository

    @GetMapping
    String reconciliation(Model model, @RequestParam(required = false) String status) {
        List<TransactionReconciliation> recs
        if ("matched".equals(status)) {
            recs = reconciliationService.getMatchedReconciliations()
        } else if ("unmatched".equals(status)) {
            recs = reconciliationService.getUnmatchedReconciliations()
        } else if ("ambiguous".equals(status)) {
            recs = reconciliationRepository.findByStatusOrderByCreatedAtDesc(ReconciliationStatus.AMBIGUOUS)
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

                    // Query DB for matching transactions by amount + date (efficient)
                    def txns = transactionRepository.findByAmountAndDate(amount, date)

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

    @PostMapping("/{id}/ambiguous")
    String markAmbiguous(@PathVariable Long id, @RequestParam String reason, RedirectAttributes redirectAttributes) {
        try {
            inputValidator.validateId(id, "reconciliation")
            reconciliationService.markAmbiguous(id, reason)
            redirectAttributes.addFlashAttribute("success", "Marked as ambiguous - requires manual selection")
        } catch (Exception e) {
            log.error("Error marking ambiguous: {}", e.message)
            redirectAttributes.addFlashAttribute("error", e.message)
        }
        return "redirect:/reconciliation"
    }

    // ─── PRIVATE ─────────────────────────────────────────────────

    private List<Map<String, String>> parseCsv(String content) {
        List<Map<String, String>> result = []
        CSVFormat format = CSVFormat.DEFAULT.withFirstRecordAsHeader()
        StringReader reader = new StringReader(content)

        try {
            CSVParser parser = format.parse(reader)
            parser.each { record ->
                Map<String, String> row = [:]
                record.toMap().each { k, v ->
                    row[k.toLowerCase()] = v ?: ""
                }
                result << row
            }
        } catch (IOException e) {
            log.error("CSV parsing failed: {}", e.message)
            throw new RuntimeException("Invalid CSV format: ${e.message}", e)
        } finally {
            reader.close()
        }

        return result
    }
}
