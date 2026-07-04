package com.trading.app.service

import com.trading.app.entity.account.AccountTransfer
import com.trading.app.entity.ReconciliationStatus
import com.trading.app.repository.AccountTransferRepository
import com.trading.app.repository.AccountRepository
import groovy.transform.PackageScope
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.Date
import java.time.LocalDate

@Service
class AccountTransferService {

    @PackageScope final AccountTransferRepository transferRepository
    @PackageScope final AccountRepository accountRepository

    AccountTransferService(AccountTransferRepository transferRepository,
                          AccountRepository accountRepository) {
        this.transferRepository = transferRepository
        this.accountRepository = accountRepository
    }

    /**
     * Create internal transfer between two accounts.
     * Both accounts must exist. Creates reconcilable entry for bank statement matching.
     */
    @Transactional
    AccountTransfer createTransfer(Long fromAccountId, Long toAccountId, BigDecimal amount, String description) {
        def fromAccount = accountRepository.findById(fromAccountId)
            .orElseThrow { new IllegalArgumentException("From account not found: $fromAccountId") }
        def toAccount = accountRepository.findById(toAccountId)
            .orElseThrow { new IllegalArgumentException("To account not found: $toAccountId") }

        if (fromAccount.id == toAccount.id) {
            throw new IllegalArgumentException("Cannot transfer to the same account")
        }

        def transfer = new AccountTransfer(
            fromAccount: fromAccount,
            toAccount: toAccount,
            amount: amount,
            transferDate: LocalDate.now(),
            description: description,
            reconciliationStatus: ReconciliationStatus.PENDING
        )

        return transferRepository.save(transfer)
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
