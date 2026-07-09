package com.trading.app.service
import groovy.transform.PackageScope
import com.trading.app.exception.BusinessRuleViolationException
import com.trading.app.exception.InvalidPartyException

import com.trading.app.entity.*
import com.trading.app.entity.account.*
import com.trading.app.entity.party.*
import com.trading.app.entity.ledger.*
import com.trading.app.repository.*
import com.trading.app.service.BalanceCalculator
import com.trading.app.util.InputValidator
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate

/**
 * SettlementService — handles party settlement and settlement history.
 * Provides tools for:
 * • Party settlement (clearing all open dues via a single payment)
 * • Settlement history tracking
 * • Settlement aging analysis
 *
 * For reconciliation (variance reports, adjustments against external statements),
 * see PartyReconciliationService.
 */
@Service
class SettlementService {

    @PackageScope final PartyRepository partyRepository
    @PackageScope final TransactionRepository transactionRepository
    @PackageScope final AccountRepository accountRepository
    @PackageScope final BalanceCalculator balanceCalculator
    @PackageScope final InputValidator inputValidator
    @PackageScope final TransactionService transactionService

    SettlementService(PartyRepository partyRepository, TransactionRepository transactionRepository, AccountRepository accountRepository, BalanceCalculator balanceCalculator, InputValidator inputValidator, TransactionService transactionService) {
        this.partyRepository = partyRepository
        this.transactionRepository = transactionRepository
        this.accountRepository = accountRepository
        this.balanceCalculator = balanceCalculator
        this.inputValidator = inputValidator
        this.transactionService = transactionService
    }

    // ─── SETTLEMENT ──────────────────────────────────────────────────────────

    /**
     * Settle a party — mark all their open transactions as fully paid with a single settlement payment.
     * Used when receiving a lump-sum payment that covers all outstanding dues.
     * Atomically creates settlement record, updates all transactions, and recalculates party balance.
     *
     * @param partyId Party ID to settle
     * @param settlementDate Date of settlement
     * @param accountId Cash/bank account to record the payment in
     * @param remarks Optional remarks for the settlement
     * @return Settlement details with transaction count and amount settled
     * @throws BusinessRuleViolationException if there is nothing to settle
     */
    @Transactional
    Map settleParty(Long partyId, LocalDate settlementDate, Long accountId, String remarks = null) {
        def party = partyRepository.findByIdForUpdate(partyId)
            .orElseThrow { new InvalidPartyException("Party not found: $partyId") }

        def account = accountRepository.findById(accountId)
            .orElseThrow { new InvalidPartyException("Account not found: $accountId") }

        // Get all unsettled transactions (exclude closed FY transactions)
        def transactions = transactionRepository.findByPartyId(partyId)
        def unsettledTransactions = transactions.findAll { it.dueAmount > 0 && it.closedAt == null }

        if (unsettledTransactions.empty) {
            throw new BusinessRuleViolationException(
                "No unsettled transactions found for party '${party.name}' (closed FY transactions are excluded)"
            )
        }

        // Calculate total due amount
        BigDecimal totalDue = unsettledTransactions.sum { it.dueAmount } ?: 0.0

        if (totalDue <= 0) {
            throw new BusinessRuleViolationException("Total due amount is not positive")
        }

        inputValidator.validateAmount(totalDue)

        // Apply the settlement directly as a PaymentHistory entry on each unsettled transaction.
        // We do NOT create an additional umbrella CashPayment row — that would double-count the
        // cash inflow on the chosen account (the PaymentHistory entries already credit it).
        unsettledTransactions.each { txn ->
            transactionService.addPaymentRecord(
                txn,
                txn.dueAmount,
                settlementDate ?: LocalDate.now(),
                "CASH",
                null,
                "Settlement payment",
                account
            )
            txn.updatePaymentState()
            transactionRepository.save(txn)
        }

        // Recalculate party balance from the now-paid transactions
        balanceCalculator.recalculatePartyBalance(party, transactions)
        partyRepository.save(party)

        return [
            message: "Party '${party.name}' settled successfully",
            transactionsSettled: unsettledTransactions.size(),
            amountSettled: totalDue,
            settlementDate: settlementDate ?: LocalDate.now(),
            partyCurrentBalance: party.currentBalance
        ]
    }

    // ─── SETTLEMENT HISTORY ──────────────────────────────────────────────────

    /**
     * Get settlement history for a party.
     * Tracks all past settlements and their status.
     */
    @Transactional(readOnly = true)
    List<Map> getSettlementHistory(Long partyId) {
        def party = partyRepository.findById(partyId)
            .orElseThrow { new InvalidPartyException("Party not found: $partyId") }

        def transactions = transactionRepository.findByPartyId(partyId)

        // Group transactions by their settlement status
        def settled = transactions.findAll { it.dueAmount <= 0 }
        def unsettled = transactions.findAll { it.dueAmount > 0 }

        return [
            party: party,
            totalTransactions: transactions.size(),
            settledCount: settled.size(),
            settledAmount: settled.sum { it.amount } ?: 0.0,
            unsettledCount: unsettled.size(),
            unsettledAmount: unsettled.sum { it.dueAmount } ?: 0.0,
            settlements: settled.collect { txn ->
                [
                    transactionId: txn.id,
                    transactionDate: txn.transactionDate,
                    amount: txn.amount,
                    paidAmount: txn.paidAmount,
                    paymentCount: txn.paymentHistory?.size() ?: 0,
                    lastPaymentDate: txn.paymentHistory?.sort { it.paymentDate }?.last()?.paymentDate
                ]
            }
        ]
    }

    /**
     * Get detailed settlement analysis.
     * Shows which transactions are pending payment and their age.
     */
    @Transactional(readOnly = true)
    Map getSettlementAnalysis(Long partyId) {
        def party = partyRepository.findById(partyId)
            .orElseThrow { new InvalidPartyException("Party not found: $partyId") }

        def transactions = transactionRepository.findByPartyId(partyId)
        def unsettled = transactions.findAll { it.dueAmount > 0 }

        LocalDate today = LocalDate.now()
        def thirtyDaysAgo = today.minusDays(30).atStartOfDay()
        def sixtyDaysAgo  = today.minusDays(60).atStartOfDay()
        def ninetyDaysAgo = today.minusDays(90).atStartOfDay()

        // Bucket unsettled transactions by age
        def current = unsettled.findAll { it.transactionDate.isAfter(thirtyDaysAgo) }
        def thirtyPlus = unsettled.findAll { it.transactionDate.isAfter(sixtyDaysAgo) && !current.contains(it) }
        def sixtyPlus = unsettled.findAll { it.transactionDate.isAfter(ninetyDaysAgo) && !current.contains(it) && !thirtyPlus.contains(it) }
        def ninetyPlus = unsettled.findAll { it.transactionDate.isBefore(ninetyDaysAgo) }

        return [
            party: party,
            totalDue: unsettled.sum { it.dueAmount } ?: 0.0,
            dueByAge: [
                current: [
                    count: current.size(),
                    amount: current.sum { it.dueAmount } ?: 0.0
                ],
                thirtyPlus: [
                    count: thirtyPlus.size(),
                    amount: thirtyPlus.sum { it.dueAmount } ?: 0.0
                ],
                sixtyPlus: [
                    count: sixtyPlus.size(),
                    amount: sixtyPlus.sum { it.dueAmount } ?: 0.0
                ],
                ninetyPlus: [
                    count: ninetyPlus.size(),
                    amount: ninetyPlus.sum { it.dueAmount } ?: 0.0
                ]
            ],
            oldestUnpaidTransaction: unsettled.sort { it.transactionDate }.first()?.transactionDate
        ]
    }
}
