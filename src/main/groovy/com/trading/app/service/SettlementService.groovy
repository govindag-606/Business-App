package com.trading.app.service
import com.trading.app.exception.InvalidPartyException

import com.trading.app.exception.ValidationException
import com.trading.app.entity.*
import com.trading.app.repository.*
import com.trading.app.util.BalanceCalculator
import com.trading.app.util.InputValidator
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate

/**
 * SettlementService — handles party settlement and reconciliation.
 * Provides tools for:
 * • Party settlement (clearing all open dues via a single payment)
 * • Reconciliation (verifying balances against external statements)
 * • Settlement history tracking
 * • Multi-party offset calculations
 */
@Service
class SettlementService {

    private final PartyRepository partyRepository
    private final TransactionRepository transactionRepository
    private final PaymentHistoryRepository paymentHistoryRepository
    private final CashPaymentRepository cashPaymentRepository
    private final AccountRepository accountRepository
    private final BalanceCalculator balanceCalculator
    private final InputValidator inputValidator
    private final CashPaymentService cashPaymentService
    private final TransactionService transactionService

    SettlementService(PartyRepository partyRepository, TransactionRepository transactionRepository, PaymentHistoryRepository paymentHistoryRepository, CashPaymentRepository cashPaymentRepository, AccountRepository accountRepository, BalanceCalculator balanceCalculator, InputValidator inputValidator, CashPaymentService cashPaymentService, TransactionService transactionService) {
        this.partyRepository = partyRepository
        this.transactionRepository = transactionRepository
        this.paymentHistoryRepository = paymentHistoryRepository
        this.cashPaymentRepository = cashPaymentRepository
        this.accountRepository = accountRepository
        this.balanceCalculator = balanceCalculator
        this.inputValidator = inputValidator
        this.cashPaymentService = cashPaymentService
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
     */
    @Transactional
    Map settleParty(Long partyId, LocalDate settlementDate, Long accountId, String remarks = null) {
        def party = partyRepository.findByIdForUpdate(partyId)
            .orElseThrow { new InvalidPartyException("Party not found: $partyId") }

        def account = accountRepository.findById(accountId)
            .orElseThrow { new InvalidPartyException("Account not found: $accountId") }

        // Get all unsettled transactions
        def transactions = transactionRepository.findByPartyId(partyId)
        def unsettledTransactions = transactions.findAll { it.dueAmount > 0 }

        if (unsettledTransactions.empty) {
            return [
                success: false,
                message: "No unsettled transactions found for party '${party.name}'",
                transactionsSettled: 0,
                amountSettled: 0.0
            ]
        }

        // Calculate total due amount
        BigDecimal totalDue = unsettledTransactions.sum { it.dueAmount } ?: 0.0

        if (totalDue <= 0) {
            return [
                success: false,
                message: "Total due amount is not positive",
                transactionsSettled: 0,
                amountSettled: 0.0
            ]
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
            success: true,
            message: "Party '${party.name}' settled successfully",
            transactionsSettled: unsettledTransactions.size(),
            amountSettled: totalDue,
            settlementDate: settlementDate ?: LocalDate.now(),
            partyCurrentBalance: party.currentBalance
        ]
    }

    // ─── RECONCILIATION ──────────────────────────────────────────────────────

    /**
     * Get comprehensive reconciliation report for a party.
     * Compares our calculated balance against what the party/system claims.
     * Useful for month-end reconciliation and identifying discrepancies.
     *
     * @param partyId Party ID
     * @param claimedBalance Party's claimed balance (from external statement)
     * @return Reconciliation details and variance analysis
     */
    @Transactional(readOnly = true)
    Map getReconciliationReport(Long partyId, BigDecimal claimedBalance = null) {
        def party = partyRepository.findById(partyId)
            .orElseThrow { new InvalidPartyException("Party not found: $partyId") }

        def transactions = transactionRepository.findByPartyId(partyId)
        def cashPayments = cashPaymentRepository.findByPartyIdWithAccounts(partyId)

        // Calculate running balance
        BigDecimal runningBalance = 0.0
        def balanceHistory = []

        transactions.sort { it.transactionDate }.each { txn ->
            def movement = txn.type == TransactionType.SALE ? txn.amount : -txn.amount
            runningBalance += movement

            balanceHistory << [
                date: txn.transactionDate,
                type: "TRANSACTION",
                transactionType: txn.type,
                reference: "Txn #$txn.id",
                amount: txn.amount,
                paid: txn.paidAmount,
                due: txn.dueAmount,
                movement: movement,
                balance: runningBalance
            ]
        }

        // Add cash payments
        cashPayments.each { p ->
            def movement = p.type == PaymentType.RECEIVED ? -p.amount : p.amount
            runningBalance += movement

            balanceHistory << [
                date: p.paymentDate,
                type: "PAYMENT",
                paymentType: p.type,
                reference: p.referenceNumber ?: "Payment #$p.id",
                amount: p.amount,
                movement: movement,
                balance: runningBalance
            ]
        }

        // Sort chronologically
        balanceHistory = balanceHistory.sort { it.date }

        // Calculate variance
        BigDecimal variance = claimedBalance != null ? (claimedBalance - party.currentBalance) : null

        return [
            party: party,
            ourCalculatedBalance: party.currentBalance,
            claimedBalance: claimedBalance,
            variance: variance,
            variancePercent: variance && party.currentBalance != 0 ?
                variance.divide(party.currentBalance, 6, BigDecimal.ROUND_HALF_UP).multiply(100G).setScale(2, BigDecimal.ROUND_HALF_UP) : null,
            reconciled: variance == null || variance == 0,
            transactionCount: transactions.size(),
            paymentCount: cashPayments.size(),
            totalSales: transactions.findAll { it.type == TransactionType.SALE }.sum { it.amount } ?: 0.0,
            totalPurchases: transactions.findAll { it.type == TransactionType.PURCHASE }.sum { it.amount } ?: 0.0,
            totalPaid: transactions.sum { it.paidAmount } ?: 0.0,
            totalDue: transactions.sum { it.dueAmount } ?: 0.0,
            balanceHistory: balanceHistory
        ]
    }

    /**
     * Reconcile a party's balance by adjusting for identified discrepancies.
     * Creates an adjustment entry to account for reconciliation variance.
     *
     * @param partyId Party ID
     * @param variance Amount to adjust (positive = party owes us more, negative = we owe them more)
     * @param reason Reason for adjustment
     * @param accountId Account to record adjustment in
     * @return Adjustment record details
     */
    @Transactional
    Map adjustForReconciliation(Long partyId, BigDecimal variance, String reason, Long accountId) {
        def party = partyRepository.findByIdForUpdate(partyId)
            .orElseThrow { new InvalidPartyException("Party not found: $partyId") }

        def account = accountRepository.findById(accountId)
            .orElseThrow { new InvalidPartyException("Account not found: $accountId") }

        if (variance == null || variance == 0) {
            throw new ValidationException("Variance amount must be non-zero")
        }

        inputValidator.validateAmount(variance.abs())

        // Create adjustment payment record
        def adjustment = new CashPayment(
            party: party,
            type: variance > 0 ? PaymentType.RECEIVED : PaymentType.PAID,
            amount: variance.abs(),
            paymentMode: PaymentMode.CASH,
            description: "Reconciliation adjustment",
            paymentDate: LocalDate.now(),
            account: account,
            remarks: "Reconciliation variance: $reason"
        )

        // Use the variant that updates party.advanceBalance — without it the variance
        // would never reach the party's balance and the reconciliation would be a no-op.
        cashPaymentService.createCashPaymentWithAdvanceUpdate(adjustment, party)

        // Recalculate currentBalance from transactions (independent of advanceBalance)
        def transactions = transactionRepository.findByPartyId(partyId)
        balanceCalculator.recalculatePartyBalance(party, transactions)
        partyRepository.save(party)

        return [
            success: true,
            adjustmentType: variance > 0 ? "Credit" : "Debit",
            adjustmentAmount: variance.abs(),
            reason: reason,
            partyNewBalance: party.currentBalance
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
