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
 * Phase 4c: Loan EMI with correct principal / interest split.
 *
 * The old "Transfer" from bank → loan collapsed the whole EMI as principal and lost
 * the interest expense from P&L. This endpoint captures both pieces and posts the
 * standard 3-line journal:
 *
 *   Dr Loan A/c           principal
 *   Dr Interest Paid      interest
 *   Cr Bank A/c           principal + interest
 */
@Controller
@RequestMapping("/loan-repay")
class LoanRepaymentController {

    private final AccountService accountService
    private final JournalService journalService
    private final FinancialYearService financialYearService
    private final JournalEntryRepository journalEntryRepository

    LoanRepaymentController(AccountService accountService, JournalService journalService, FinancialYearService financialYearService, JournalEntryRepository journalEntryRepository) {
        this.accountService = accountService
        this.journalService = journalService
        this.financialYearService = financialYearService
        this.journalEntryRepository = journalEntryRepository
    }

    @GetMapping
    String form(Model model) {
        model.addAttribute("liabilityAccounts", accountService.getAllAccounts().findAll { it.type == AccountType.LIABILITY })
        model.addAttribute("bankAccounts",      accountService.getAssetAccounts())
        return "loan-repay-form"
    }

    @PostMapping
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('FIRM_EDITOR')")
    String submit(@RequestParam Long loanAccountId,
                  @RequestParam Long bankAccountId,
                  @RequestParam BigDecimal principal,
                  @RequestParam(required = false, defaultValue = "0") BigDecimal interest,
                  @RequestParam(required = false) String remarks,
                  @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate paymentDate,
                  RedirectAttributes redirect) {
        try {
            principal = principal?.setScale(2, java.math.RoundingMode.HALF_UP)   // 1000 and 1000.00 are the same repayment
            interest = interest?.setScale(2, java.math.RoundingMode.HALF_UP)
            if (principal == null || principal.signum() < 0 || interest == null || interest.signum() < 0)
                throw new ValidationException("Principal and interest must be non-negative.")
            if (principal.signum() == 0 && interest.signum() == 0)
                throw new ValidationException("At least one of principal or interest must be > 0.")

            def loan     = accountService.getById(loanAccountId)
            def bank     = accountService.getById(bankAccountId)
            if (loan.type != AccountType.LIABILITY)
                throw new ValidationException("Selected loan account is not a LIABILITY account.")
            AccountService.requireMoneyAccount(bank, "Loan repayment")

            def interestLedger = accountService.findSystemAccount("Interest Paid")
            if (interest.signum() > 0 && interestLedger == null)
                throw new ValidationException("Interest Paid chart account missing — restart app to seed.")

            LocalDate effective = paymentDate ?: LocalDate.now()
            String fy = financialYearService.calculateFinancialYear(effective)
            if (financialYearService.getClosedFinancialYears().contains(fy)) {
                throw new ValidationException("Cannot post loan repayment in closed financial year ${fy}.")
            }

            // Deterministic sourceRef: same (loan, date, principal, interest) can't be posted twice (prevents double-submit).
            String sourceRef = "loanRepay:${loan.id}:${effective}:${principal}:${interest}" as String
            if (!journalEntryRepository.findBySourceRef(sourceRef).isEmpty()) {
                throw new ValidationException("An identical repayment has already been posted for this loan on ${effective}. Change amount or date to record another.")
            }

            BigDecimal owed = accountService.computeBalance(loan)
            if (principal > owed)
                throw new ValidationException("Principal ₹${principal} is more than the ₹${owed} still owed on '${loan.accountHolderName}'. Enter the extra as interest if it was a charge.")

            BigDecimal total = principal + interest
            def lines = []
            if (principal.signum() > 0) lines << journalService.debit(loan,            principal)
            if (interest .signum() > 0) lines << journalService.debit(interestLedger,  interest)
            lines << journalService.credit(bank, total)

            journalService.post(
                VoucherType.PAYMENT, effective,
                remarks ?: "EMI on ${loan.accountHolderName}",
                lines, null, sourceRef, fy
            )
            redirect.addFlashAttribute("success", "Loan EMI recorded: ₹${principal} principal + ₹${interest} interest.")
        } catch (com.trading.app.exception.DomainException | IllegalArgumentException | IllegalStateException e) {
            redirect.addFlashAttribute("error", e.message)
        }
        return "redirect:/accounts"
    }
}
