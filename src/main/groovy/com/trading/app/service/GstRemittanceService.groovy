package com.trading.app.service

import com.trading.app.entity.account.Account
import com.trading.app.entity.account.AccountType
import com.trading.app.entity.ledger.JournalLine
import com.trading.app.entity.ledger.VoucherType
import com.trading.app.exception.ValidationException
import com.trading.app.repository.AccountRepository
import com.trading.app.repository.JournalEntryRepository
import com.trading.app.repository.JournalLineRepository
import groovy.transform.PackageScope
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

import java.time.LocalDate
import java.time.YearMonth

/**
 * NEW-G: record a monthly GST remittance to the government (what a firm does after filing GSTR-3B).
 *
 * The Indian flow: Output GST (collected on sales, a liability) is cleared by (a) using Input GST
 * (ITC paid on purchases, an asset) and (b) paying the net in cash. This service records only the
 * accounting entry — the user files GSTR-3B and pays on gst.gov.in themselves (per gst-compliance
 * skill's "prepare, never submit" rule).
 *
 * Journal posted:
 *   Dr  GST Output        outputToClear   (liability reduced)
 *   Cr  GST Input         inputToUse      (asset reduced)
 *   Cr  Bank              cashPaid        (bank reduced)
 * Invariant: outputToClear == inputToUse + cashPaid.
 * Idempotent via sourceRef "gstRemittance:yyyy-MM" — one remittance per period per firm.
 */
@Service
class GstRemittanceService {

    @PackageScope final AccountRepository accountRepository
    @PackageScope final JournalEntryRepository journalEntryRepository
    @PackageScope final JournalLineRepository journalLineRepository
    @PackageScope final JournalService journalService
    @PackageScope final FinancialYearService financialYearService

    GstRemittanceService(AccountRepository accountRepository,
                         JournalEntryRepository journalEntryRepository,
                         JournalLineRepository journalLineRepository,
                         JournalService journalService,
                         FinancialYearService financialYearService) {
        this.accountRepository = accountRepository
        this.journalEntryRepository = journalEntryRepository
        this.journalLineRepository = journalLineRepository
        this.journalService = journalService
        this.financialYearService = financialYearService
    }

    /** Current GST Output liability and GST Input asset balances as of a date. Null = today. */
    @Transactional(readOnly = true)
    Map<String, BigDecimal> getBalances(LocalDate asOf = null) {
        LocalDate upto = asOf ?: LocalDate.now()
        LocalDate from = LocalDate.of(1900, 1, 1)
        Account output = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("GST Output")
        Account input  = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("GST Input")
        // sumSignedBalance = debit − credit. Output (liability) sits natural-Cr so flip sign for display.
        BigDecimal outputBal = output ? -(journalLineRepository.sumSignedBalance(output.id, from, upto) ?: 0.0G) : 0.0G
        BigDecimal inputBal  = input  ?  (journalLineRepository.sumSignedBalance(input.id,  from, upto) ?: 0.0G) : 0.0G
        return [output: outputBal.max(0.0G), input: inputBal.max(0.0G)]
    }

    /** Previously posted remittance for a period, or null. */
    @Transactional(readOnly = true)
    def findForPeriod(YearMonth period) {
        def hits = journalEntryRepository.findBySourceRef("gstRemittance:${period}" as String)
        return hits.isEmpty() ? null : hits.first()
    }

    /**
     * Record the remittance and post the journal. The three amounts must tie out:
     * outputToClear == inputToUse + cashPaid. cashPaid > 0 requires a Bank/Cash account.
     */
    @Transactional
    def postRemittance(YearMonth period,
                       BigDecimal outputToClear,
                       BigDecimal inputToUse,
                       BigDecimal cashPaid,
                       Long bankAccountId,
                       LocalDate paymentDate,
                       String remarks) {
        if (period == null) throw new ValidationException("Return period is required (yyyy-MM).")
        outputToClear = (outputToClear ?: 0.0G).setScale(2, java.math.RoundingMode.HALF_UP)
        inputToUse    = (inputToUse    ?: 0.0G).setScale(2, java.math.RoundingMode.HALF_UP)
        cashPaid      = (cashPaid      ?: 0.0G).setScale(2, java.math.RoundingMode.HALF_UP)
        if (outputToClear.signum() <= 0) throw new ValidationException("Output GST to clear must be > 0.")
        if (inputToUse.signum() < 0 || cashPaid.signum() < 0) throw new ValidationException("Amounts cannot be negative.")
        if ((inputToUse + cashPaid).compareTo(outputToClear) != 0) {
            throw new ValidationException("Input credit used (₹${inputToUse}) + cash paid (₹${cashPaid}) must equal Output cleared (₹${outputToClear}).")
        }

        LocalDate effective = paymentDate ?: LocalDate.now()
        String fy = financialYearService.calculateFinancialYear(effective)
        if (financialYearService.getClosedFinancialYears().contains(fy)) {
            throw new ValidationException("Cannot record a GST remittance in closed financial year ${fy}.")
        }

        String sourceRef = "gstRemittance:${period}" as String
        if (!journalEntryRepository.findBySourceRef(sourceRef).isEmpty()) {
            throw new ValidationException("A GST remittance for ${period} is already recorded. Delete it first to re-post.")
        }

        Account output = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("GST Output")
        Account input  = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("GST Input")
        if (output == null || input == null) {
            throw new ValidationException("Chart of accounts not seeded: GST Output / GST Input missing. Restart the app.")
        }

        // Balance check against actual ledger balances as of payment date
        def bal = getBalances(effective)
        if (outputToClear.compareTo(bal.output) > 0) {
            throw new ValidationException("Cannot clear more Output GST (₹${outputToClear}) than the ledger holds (₹${bal.output}) as of ${effective}.")
        }
        if (inputToUse.compareTo(bal.input) > 0) {
            throw new ValidationException("Cannot use more Input GST (₹${inputToUse}) than ITC available (₹${bal.input}) as of ${effective}.")
        }

        Account bank = null
        if (cashPaid.signum() > 0) {
            if (bankAccountId == null) throw new ValidationException("Cash portion requires a Bank or Cash account.")
            bank = accountRepository.findById(bankAccountId)
                .orElseThrow { new ValidationException("Account not found: ${bankAccountId}") }
            if (bank.type != AccountType.CASH && bank.type != AccountType.BANK) {
                throw new ValidationException("Payment account must be CASH or BANK, not ${bank.type}.")
            }
        }

        List<JournalLine> lines = [ journalService.debit(output, outputToClear) ]
        if (inputToUse.signum() > 0) lines << journalService.credit(input, inputToUse)
        if (cashPaid.signum()   > 0) lines << journalService.credit(bank,  cashPaid)

        return journalService.post(
            VoucherType.JOURNAL,
            effective,
            remarks ?: "GST remittance for ${period} (ITC ₹${inputToUse} + cash ₹${cashPaid})",
            lines,
            null,
            sourceRef,
            fy
        )
    }
}
