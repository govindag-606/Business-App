package com.trading.app.service
import groovy.transform.PackageScope
import com.trading.app.exception.InvalidPartyException
import com.trading.app.exception.ValidationException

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
 * PartyReconciliationService — verifies party balances against external statements.
 * Produces a chronological balance-history report and applies adjustment entries
 * for identified variances.
 *
 * Distinct from ReconciliationService, which matches bank-statement lines against
 * payment records.
 */
@Service
class PartyReconciliationService {

    @PackageScope final PartyRepository partyRepository
    @PackageScope final TransactionRepository transactionRepository
    @PackageScope final CashPaymentRepository cashPaymentRepository
    @PackageScope final AccountRepository accountRepository
    @PackageScope final BalanceCalculator balanceCalculator
    @PackageScope final InputValidator inputValidator
    @PackageScope final CashPaymentService cashPaymentService

    PartyReconciliationService(PartyRepository partyRepository, TransactionRepository transactionRepository, CashPaymentRepository cashPaymentRepository, AccountRepository accountRepository, BalanceCalculator balanceCalculator, InputValidator inputValidator, CashPaymentService cashPaymentService) {
        this.partyRepository = partyRepository
        this.transactionRepository = transactionRepository
        this.cashPaymentRepository = cashPaymentRepository
        this.accountRepository = accountRepository
        this.balanceCalculator = balanceCalculator
        this.inputValidator = inputValidator
        this.cashPaymentService = cashPaymentService
    }

    /**
     * Get comprehensive reconciliation report for a party.
     * Compares our calculated balance against what the party/system claims.
     * Useful for month-end reconciliation and identifying discrepancies.
     *
     * @param partyId Party ID
     * @param claimedBalance Party's claimed balance (from external statement)
     * @param asOfDate Only events up to this date count; null or a future date means today
     * @return Reconciliation details and variance analysis
     */
    @Transactional(readOnly = true)
    Map getReconciliationReport(Long partyId, BigDecimal claimedBalance = null, LocalDate asOfDate = null) {
        def party = partyRepository.findById(partyId)
            .orElseThrow { new InvalidPartyException("Party not found: $partyId") }

        LocalDate today = LocalDate.now()
        LocalDate asOf = (asOfDate == null || asOfDate.isAfter(today)) ? today : asOfDate
        def transactions = transactionRepository.findByPartyId(partyId)
            .findAll { !it.transactionDate.toLocalDate().isAfter(asOf) }
        def cashPayments = cashPaymentRepository.findByPartyIdWithAccounts(partyId)
            .findAll { !it.paymentDate.isAfter(asOf) }
        def paidAsOf = { txn ->
            (txn.paymentHistory?.findAll { !it.paymentDate.isAfter(asOf) }?.sum { it.amount } ?: 0.0G) as BigDecimal
        }

        def notes = balanceCalculator.noteRepository?.findByPartyIdOrderByNoteDateAscIdAsc(partyId)?.findAll { !it.noteDate.isAfter(asOf) } ?: []
        def noteMovement = { it.noteType == NoteType.CREDIT ? -it.amount : it.amount }

        // Build a single chronological event stream from txns + payments, then sort once
        // and accumulate the running balance in true date order. (Earlier versions sorted
        // after assigning balance, so each row's balance reflected insertion order, not
        // chronology — e.g. a back-dated payment ended up with the post-everything balance.)
        def events = []

        transactions.each { txn ->
            def movement = txn.type == TransactionType.SALE ? txn.amount : -txn.amount
            events << [
                date: txn.transactionDate.toLocalDate(),
                type: "TRANSACTION",
                transactionType: txn.type,
                reference: "Txn #$txn.id",
                amount: txn.amount,
                paid: paidAsOf(txn),
                due: txn.amount - paidAsOf(txn),
                remarks: txn.remarks,
                movement: movement
            ]
            // Money paid on the bill. An advance used on it was counted when it was received or paid.
            (txn.paymentHistory ?: []).findAll { it.paymentMode != PaymentMode.ADVANCE && !it.paymentDate.isAfter(asOf) }.each { p ->
                boolean received = txn.type == TransactionType.SALE
                events << [date: p.paymentDate, type: "PAYMENT", paymentType: received ? PaymentType.RECEIVED : PaymentType.PAID,
                           reference: "Payment on Txn #$txn.id", amount: p.amount, remarks: p.remarks, movement: received ? -p.amount : p.amount]
            }
        }

        notes.each { n ->
            events << [date: n.noteDate, type: "NOTE", reference: n.noteNumber, amount: n.amount, remarks: n.reason, movement: noteMovement(n)]
        }

        cashPayments.each { p ->
            def movement = p.type == PaymentType.RECEIVED ? -p.amount : p.amount
            events << [
                date: p.paymentDate,
                type: "PAYMENT",
                paymentType: p.type,
                reference: p.referenceNumber ?: "Payment #$p.id",
                amount: p.amount,
                remarks: p.remarks,
                movement: movement
            ]
        }

        // Sort once, then accumulate running balance in chronological order
        BigDecimal runningBalance = 0.0G
        def balanceHistory = events.sort { it.date }.collect { ev ->
            runningBalance += ev.movement
            runningBalance = runningBalance.setScale(2, BigDecimal.ROUND_HALF_UP)
            ev + [balance: runningBalance]
        }

        // The party's statement covers everything between us (bills, payments, advances, old dues, notes), so ours must too.
        BigDecimal ourBalance = runningBalance

        // Calculate variance
        BigDecimal variance = claimedBalance != null ? (claimedBalance - ourBalance) : null

        return [
            party: party,
            asOfDate: asOf,
            historical: asOf.isBefore(today),
            ourCalculatedBalance: ourBalance,
            claimedBalance: claimedBalance,
            variance: variance,
            variancePercent: calculateVariancePercent(variance, ourBalance),
            reconciled: variance == null || variance == 0,
            transactionCount: transactions.size(),
            paymentCount: cashPayments.size(),
            totalSales: transactions.findAll { it.type == TransactionType.SALE }.sum { it.amount } ?: 0.0,
            totalPurchases: transactions.findAll { it.type == TransactionType.PURCHASE }.sum { it.amount } ?: 0.0,
            totalPaid: transactions.sum { paidAsOf(it) } ?: 0.0,
            totalDue: transactions.sum { it.amount - paidAsOf(it) } ?: 0.0,
            balanceHistory: balanceHistory
        ]
    }

    /**
     * Reconcile a party's balance by adjusting for identified discrepancies.
     * Creates an adjustment entry to account for reconciliation variance.
     *
     * @param partyId Party ID
     * @param variance Amount to adjust (their statement less our books. Positive = they owe more than our books say, so a payment to them is missing and is recorded; negative = they owe less, so a receipt from them is missing and is recorded)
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
            type: variance > 0 ? PaymentType.PAID : PaymentType.RECEIVED,
            amount: variance.abs(),
            paymentMode: AccountService.defaultModeFor(account),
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
            adjustmentType: variance > 0 ? "Debit" : "Credit",
            adjustmentAmount: variance.abs(),
            reason: reason,
            partyNewBalance: party.currentBalance
        ]
    }

    private BigDecimal calculateVariancePercent(BigDecimal variance, BigDecimal currentBalance) {
        if (variance == null || currentBalance == null || currentBalance == 0) return null
        return variance.divide(currentBalance, 6, BigDecimal.ROUND_HALF_UP)
                       .multiply(100G)
                       .setScale(2, BigDecimal.ROUND_HALF_UP)
    }
}
