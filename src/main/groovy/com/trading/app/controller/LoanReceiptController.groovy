package com.trading.app.controller

import com.trading.app.entity.account.AccountType
import com.trading.app.entity.ledger.VoucherType
import com.trading.app.exception.ValidationException
import com.trading.app.repository.JournalEntryRepository
import com.trading.app.service.AccountService
import com.trading.app.service.FinancialYearService
import com.trading.app.service.JournalService
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.mvc.support.RedirectAttributes

import java.time.LocalDate

/**
 * Loan drawdown / new borrowing — the "Loan Received" counterpart to LoanRepaymentController.
 *
 * Money comes INTO a bank/cash account and the loan owed goes up. No interest is involved
 * when you receive a loan, so this is a plain 2-line journal:
 *
 *   Dr Bank A/c     amount
 *   Cr Loan A/c     amount
 *
 * Journal-only (no business row); AccountService.computeBalance folds it in via the
 * 'loanReceive:%' prefix in JournalLineRepository.sumJournalOnlyMovements.
 */
@Controller
@RequestMapping("/loan-receive")
class LoanReceiptController {

    private final AccountService accountService
    private final JournalService journalService
    private final FinancialYearService financialYearService
    private final JournalEntryRepository journalEntryRepository

    LoanReceiptController(AccountService accountService, JournalService journalService, FinancialYearService financialYearService, JournalEntryRepository journalEntryRepository) {
        this.accountService = accountService
        this.journalService = journalService
        this.financialYearService = financialYearService
        this.journalEntryRepository = journalEntryRepository
    }

    @GetMapping
    String form(Model model) {
        model.addAttribute("liabilityAccounts", accountService.getAllAccounts().findAll { it.type == AccountType.LIABILITY })
        model.addAttribute("bankAccounts",      accountService.getAssetAccounts())
        return "loan-receive-form"
    }

    @PostMapping
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('FIRM_EDITOR')")
    String submit(@RequestParam Long loanAccountId,
                  @RequestParam Long bankAccountId,
                  @RequestParam BigDecimal amount,
                  @RequestParam(required = false) String remarks,
                  @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate receiveDate,
                  RedirectAttributes redirect) {
        try {
            amount = amount?.setScale(2, java.math.RoundingMode.HALF_UP)   // 1000 and 1000.00 are the same receipt
            if (amount == null || amount.signum() <= 0)
                throw new ValidationException("Amount received must be greater than zero.")

            def loan = accountService.getById(loanAccountId)
            def bank = accountService.getById(bankAccountId)
            if (loan.type != AccountType.LIABILITY)
                throw new ValidationException("Selected loan account is not a LIABILITY account.")
            AccountService.requireMoneyAccount(bank, "Loan received")

            LocalDate effective = receiveDate ?: LocalDate.now()
            String fy = financialYearService.calculateFinancialYear(effective)
            if (financialYearService.getClosedFinancialYears().contains(fy)) {
                throw new ValidationException("Cannot record a loan receipt in closed financial year ${fy}.")
            }

            // Deterministic sourceRef: same (loan, date, amount) can't be posted twice (prevents double-submit).
            String sourceRef = "loanReceive:${loan.id}:${effective}:${amount}" as String
            if (!journalEntryRepository.findBySourceRef(sourceRef).isEmpty()) {
                throw new ValidationException("An identical receipt has already been posted for this loan on ${effective}. Change amount or date to record another.")
            }

            def lines = [
                journalService.debit(bank, amount),
                journalService.credit(loan, amount)
            ]
            journalService.post(
                VoucherType.RECEIPT, effective,
                remarks ?: "Loan received: ${loan.accountHolderName}",
                lines, null, sourceRef, fy
            )
            redirect.addFlashAttribute("success", "Loan receipt recorded: ₹${amount} into ${bank.accountHolderName}.")
        } catch (com.trading.app.exception.DomainException | IllegalArgumentException | IllegalStateException e) {
            redirect.addFlashAttribute("error", e.message)
        }
        return "redirect:/accounts"
    }
}
