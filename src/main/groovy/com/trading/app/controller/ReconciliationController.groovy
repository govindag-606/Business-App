package com.trading.app.controller

import com.trading.app.exception.ValidationException
import com.trading.app.entity.*
import com.trading.app.entity.account.*
import com.trading.app.entity.party.*
import com.trading.app.entity.ledger.*
import com.trading.app.service.BankStatementParser
import com.trading.app.service.BankStatementRecord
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
    private final BankStatementParser bankStatementParser

    ReconciliationController(ReconciliationService reconciliationService, TransactionService transactionService, InputValidator inputValidator, BankStatementParser bankStatementParser) {
        this.reconciliationService = reconciliationService
        this.transactionService = transactionService
        this.inputValidator = inputValidator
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
            recs = reconciliationService.getAmbiguousReconciliations()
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
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('FIRM_EDITOR')")
    String importBankStatement(@RequestParam("file") MultipartFile file, RedirectAttributes redirectAttributes) {
        if (file.isEmpty()) throw new ValidationException("File is empty")

        List<BankStatementRecord> records = bankStatementParser.parse(new String(file.bytes))
        int created = 0

        records.each { record ->
            try {
                def txns = reconciliationService.findCandidateTransactions(record.amount, record.date)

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
        return "redirect:/reconciliation"
    }

    @PostMapping("/{id}/match")
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('FIRM_EDITOR')")
    String matchReconciliation(@PathVariable("id") Long id, @RequestParam("paymentId") Long paymentId, RedirectAttributes redirectAttributes) {
        inputValidator.validateId(id, "reconciliation")
        inputValidator.validateId(paymentId, "payment")
        reconciliationService.manualMatch(id, paymentId)
        redirectAttributes.addFlashAttribute("success", "Reconciliation matched successfully")
        return "redirect:/reconciliation"
    }

    @PostMapping("/{id}/unmatched")
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('FIRM_EDITOR')")
    String markUnmatched(@PathVariable("id") Long id, @RequestParam("reason") String reason, RedirectAttributes redirectAttributes) {
        inputValidator.validateId(id, "reconciliation")
        reconciliationService.markUnmatched(id, reason)
        redirectAttributes.addFlashAttribute("success", "Marked as unmatched")
        return "redirect:/reconciliation"
    }

    @PostMapping("/{id}/override")
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('FIRM_EDITOR')")
    String overrideReconciliation(@PathVariable("id") Long id, @RequestParam("reason") String reason, RedirectAttributes redirectAttributes) {
        inputValidator.validateId(id, "reconciliation")
        reconciliationService.manualOverride(id, reason)
        redirectAttributes.addFlashAttribute("success", "Reconciliation overridden")
        return "redirect:/reconciliation"
    }

    @PostMapping("/{id}/ambiguous")
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('FIRM_EDITOR')")
    String markAmbiguous(@PathVariable("id") Long id, @RequestParam("reason") String reason, RedirectAttributes redirectAttributes) {
        inputValidator.validateId(id, "reconciliation")
        reconciliationService.markAmbiguous(id, reason)
        redirectAttributes.addFlashAttribute("success", "Marked as ambiguous - requires manual selection")
        return "redirect:/reconciliation"
    }

}
