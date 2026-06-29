package com.trading.app.controller

import com.trading.app.exception.ValidationException
import com.trading.app.entity.*
import com.trading.app.service.BankStatementParser
import com.trading.app.service.BankStatementRecord
import com.trading.app.service.InvalidBankStatementException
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

@Controller
@RequestMapping("/reconciliation")
class ReconciliationController {

    private static final Logger log = LoggerFactory.getLogger(ReconciliationController.class)

    private final ReconciliationService reconciliationService
    private final TransactionService transactionService
    private final InputValidator inputValidator
    private final com.trading.app.repository.TransactionRepository transactionRepository
    private final com.trading.app.repository.TransactionReconciliationRepository reconciliationRepository
    private final BankStatementParser bankStatementParser

    ReconciliationController(ReconciliationService reconciliationService, TransactionService transactionService, InputValidator inputValidator, com.trading.app.repository.TransactionRepository transactionRepository, com.trading.app.repository.TransactionReconciliationRepository reconciliationRepository, BankStatementParser bankStatementParser) {
        this.reconciliationService = reconciliationService
        this.transactionService = transactionService
        this.inputValidator = inputValidator
        this.transactionRepository = transactionRepository
        this.reconciliationRepository = reconciliationRepository
        this.bankStatementParser = bankStatementParser
    }

    @GetMapping
    String reconciliation(Model model, @RequestParam(name = "status", required = false) String status) {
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
    String importBankStatement(@RequestParam("file") MultipartFile file, RedirectAttributes redirectAttributes) {
        try {
            if (file.isEmpty()) throw new ValidationException("File is empty")

            List<BankStatementRecord> records = bankStatementParser.parse(new String(file.bytes))
            int created = 0

            records.each { record ->
                try {
                    // Query DB for matching transactions by amount + date (efficient)
                    def txns = transactionRepository.findByAmountAndDate(record.amount, record.date)

                    txns.each { txn ->
                        reconciliationService.createPendingReconciliation(txn, record.amount, record.date)
                        created++
                    }
                } catch (Exception e) {
                    log.warn("Skipping record {} due to error: {}", record, e.message)
                }
            }

            redirectAttributes.addFlashAttribute("success", "Imported $created transactions for reconciliation")
            reconciliationService.autoMatchReconciliations()
        } catch (InvalidBankStatementException e) {
            log.error("Invalid bank statement file: {}", e.message)
            redirectAttributes.addFlashAttribute("error", "Invalid CSV format: ${e.message}")
        } catch (Exception e) {
            log.error("Error importing bank statement: {}", e.message)
            redirectAttributes.addFlashAttribute("error", "Import failed: ${e.message}")
        }
        return "redirect:/reconciliation"
    }

    @PostMapping("/{id}/match")
    String matchReconciliation(@PathVariable("id") Long id, @RequestParam("paymentId") Long paymentId, RedirectAttributes redirectAttributes) {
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
    String markUnmatched(@PathVariable("id") Long id, @RequestParam("reason") String reason, RedirectAttributes redirectAttributes) {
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
    String overrideReconciliation(@PathVariable("id") Long id, @RequestParam("reason") String reason, RedirectAttributes redirectAttributes) {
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
    String markAmbiguous(@PathVariable("id") Long id, @RequestParam("reason") String reason, RedirectAttributes redirectAttributes) {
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

}
