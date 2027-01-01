package com.trading.app.service

import com.trading.app.entity.account.AccountTransfer
import com.trading.app.entity.ReconciliationStatus
import com.trading.app.entity.ledger.VoucherType
import com.trading.app.repository.AccountTransferRepository
import com.trading.app.repository.AccountRepository
import groovy.transform.PackageScope
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.Date
import java.time.LocalDate

@Service
class AccountTransferService {

    private static final Logger log = LoggerFactory.getLogger(AccountTransferService.class)

    @PackageScope final AccountTransferRepository transferRepository
    @PackageScope final AccountRepository accountRepository
    @PackageScope final JournalService journalService
    @PackageScope final FinancialYearService financialYearService

    AccountTransferService(AccountTransferRepository transferRepository,
                          AccountRepository accountRepository,
                          JournalService journalService,
                          FinancialYearService financialYearService) {
        this.transferRepository = transferRepository
        this.accountRepository = accountRepository
        this.journalService = journalService
        this.financialYearService = financialYearService
    }

    /**
     * Create internal transfer between two accounts.
     * Both accounts must exist. Creates reconcilable entry for bank statement matching.
     * transferDate: null = today. Closed FY refused.
     */
    @Transactional
    AccountTransfer createTransfer(Long fromAccountId, Long toAccountId, BigDecimal amount, String description, LocalDate transferDate = null) {
        def fromAccount = accountRepository.findById(fromAccountId)
            .orElseThrow { new IllegalArgumentException("From account not found: $fromAccountId") }
        def toAccount = accountRepository.findById(toAccountId)
            .orElseThrow { new IllegalArgumentException("To account not found: $toAccountId") }

        if (fromAccount.id == toAccount.id) {
            throw new IllegalArgumentException("Cannot transfer to the same account")
        }
        // Loans never move through a plain transfer: a repayment may carry interest (P&L) and a
        // drawdown is new borrowing, not your own money. Use "Loan Repaid" / "Loan Received".
        if (fromAccount.type == com.trading.app.entity.account.AccountType.LIABILITY
                || toAccount.type == com.trading.app.entity.account.AccountType.LIABILITY) {
            throw new com.trading.app.exception.ValidationException(
                "Transfers move money between your Cash and Bank accounts only. " +
                "For a loan, use 'Loan Repaid' (to pay, with interest) or 'Loan Received' (new borrowing)."
            )
        }

        LocalDate effectiveDate = transferDate ?: LocalDate.now()
        String fy = financialYearService.calculateFinancialYear(effectiveDate)
        if (financialYearService.getClosedFinancialYears().contains(fy)) {
            throw new com.trading.app.exception.ValidationException("Cannot record a transfer in closed financial year ${fy}.")
        }

        def transfer = new AccountTransfer(
            fromAccount: fromAccount,
            toAccount: toAccount,
            amount: amount,
            transferDate: effectiveDate,
            description: description,
            reconciliationStatus: ReconciliationStatus.PENDING
        )

        def saved = transferRepository.save(transfer)
        postJournalForTransfer(saved)
        return saved
    }

    // Phase 1b dual-write: mirror the transfer as a balanced JournalEntry.
    //   Dr toAccount / Cr fromAccount — CASH ↔ BANK contra only.
    //   Loan moves are rejected above and go through LoanRepaymentController /
    //   LoanReceiptController instead (interest split / drawdown).
    private void postJournalForTransfer(AccountTransfer transfer) {
        def lines = [
            journalService.debit (transfer.toAccount,   transfer.amount),
            journalService.credit(transfer.fromAccount, transfer.amount)
        ]
        journalService.post(
            VoucherType.CONTRA,
            transfer.transferDate,
            transfer.description ?: "Transfer: ${transfer.fromAccount.accountHolderName} → ${transfer.toAccount.accountHolderName}",
            lines,
            null,
            "accountTransfer:${transfer.id}" as String,
            null
        )
    }

    /**
     * NEW-A (owner-approved 2026-12-30): delete a transfer and post a today-dated
     * journal reversal so the audit trail is preserved. Closed-FY lock refuses.
     */
    @Transactional
    void deleteTransfer(Long transferId) {
        def transfer = transferRepository.findById(transferId)
            .orElseThrow { new IllegalArgumentException("Transfer not found: $transferId") }
        LocalDate today = LocalDate.now()
        String origFy = financialYearService.calculateFinancialYear(transfer.transferDate)
        if (financialYearService.getClosedFinancialYears().contains(origFy)) {
            throw new com.trading.app.exception.ValidationException(
                "Cannot delete a transfer from closed financial year ${origFy}."
            )
        }
        journalService.reverseBySourceRef(
            "accountTransfer:${transferId}" as String,
            today,
            financialYearService.calculateFinancialYear(today)
        )
        transferRepository.delete(transfer)
    }

    /**
     * Mark transfer as matched (reconciled with bank statement).
     */
    @Transactional
    AccountTransfer reconcileTransfer(Long transferId) {
        def transfer = transferRepository.findById(transferId)
            .orElseThrow { new IllegalArgumentException("Transfer not found: $transferId") }

        transfer.reconciliationStatus = ReconciliationStatus.MATCHED
        transfer.reconciliationDate = new Date()
        return transferRepository.save(transfer)
    }

    AccountTransfer findById(Long id) {
        transferRepository.findById(id).orElse(null)
    }

    /** Most recent 20 transfers across all accounts, newest first. */
    List<AccountTransfer> getRecentTransfers() {
        transferRepository.findTop20ByOrderByTransferDateDesc()
    }

    /**
     * Get all transfers for an account (both inbound and outbound).
     */
    List<AccountTransfer> getAccountTransfers(Long accountId) {
        transferRepository.findByFromAccountIdOrToAccountIdOrderByTransferDateDesc(accountId, accountId)
    }

    /**
     * Get unreconciled transfers for an account.
     */
    List<AccountTransfer> getUnreconciledTransfers(Long accountId) {
        def outbound = transferRepository.findByFromAccountIdAndReconciliationStatus(
            accountId, ReconciliationStatus.PENDING
        )
        def inbound = transferRepository.findByToAccountIdAndReconciliationStatus(
            accountId, ReconciliationStatus.PENDING
        )
        (outbound + inbound).sort { it.transferDate }
    }
}
