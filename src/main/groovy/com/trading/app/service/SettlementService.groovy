package com.trading.app.service
import groovy.transform.PackageScope
import com.trading.app.exception.InvalidPartyException

import com.trading.app.entity.*
import com.trading.app.entity.account.*
import com.trading.app.entity.party.*
import com.trading.app.entity.ledger.*
import com.trading.app.repository.*
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate

/**
 * SettlementService — handles party settlement and settlement history.
 * Provides tools for:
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

    SettlementService(PartyRepository partyRepository, TransactionRepository transactionRepository) {
        this.partyRepository = partyRepository
        this.transactionRepository = transactionRepository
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
