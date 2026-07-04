package com.trading.app.service

import com.trading.app.dto.PartyDTO
import com.trading.app.entity.ledger.PaymentMode
import com.trading.app.entity.ledger.PaymentType
import com.trading.app.entity.ledger.TransactionType
import com.trading.app.entity.party.Party
import com.trading.app.exception.InvalidPartyException
import com.trading.app.repository.CashPaymentRepository
import com.trading.app.repository.PartyRepository
import com.trading.app.repository.TransactionRepository
import groovy.transform.PackageScope
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
/**
 * Party balance calculations: recalculation, summaries, ledger, limit status.
 * Separated from PartyService (CRUD) for single responsibility.
 */
@Service
class PartyBalanceService {

    @PackageScope final PartyRepository partyRepository
    @PackageScope final TransactionRepository transactionRepository
    @PackageScope final CashPaymentRepository cashPaymentRepository
    @PackageScope final BalanceCalculator balanceCalculator
    @PackageScope final AdvanceBalanceCalculator advanceBalanceCalculator

    PartyBalanceService(PartyRepository partyRepository, TransactionRepository transactionRepository, CashPaymentRepository cashPaymentRepository, BalanceCalculator balanceCalculator, AdvanceBalanceCalculator advanceBalanceCalculator) {
        this.partyRepository = partyRepository
        this.transactionRepository = transactionRepository
        this.cashPaymentRepository = cashPaymentRepository
        this.balanceCalculator = balanceCalculator
        this.advanceBalanceCalculator = advanceBalanceCalculator
    }

    /**
     * Recalculate party balance from all transactions and payments.
     * CRITICAL: Uses pessimistic write lock to prevent concurrent balance corruption.
     */
    @Transactional
    void recalculatePartyBalance(Long partyId) {
        def party = partyRepository.findByIdForUpdate(partyId)
            .orElseThrow { new InvalidPartyException("Party not found: $partyId") }
        def transactions = transactionRepository.findByPartyId(partyId)
        // currentBalance reflects transactions only; opening balance lives in
        // the advance bucket. They merge only when user explicitly applies advance
        // via Cash Payment / Add Payment.
        balanceCalculator.recalculatePartyBalance(party, transactions)
        partyRepository.save(party)
    }

    Map calculateNetPosition(Long partyId, PartyDTO party) {
        def transactions = transactionRepository.findByPartyIdAndTransactionDateBetweenWithPayments(
            partyId, LocalDate.now().minusDays(30).atStartOfDay(), LocalDate.now().atTime(23, 59, 59)
        )
        return balanceCalculator.calculateNetPosition(new Party(id: partyId), transactions)
    }

    Map getPartySummary(Long partyId, PartyDTO partyDTO) {
        def party = partyDTO
        def transactions = transactionRepository.findByPartyId(partyId)

        BigDecimal openingForDisplay = readOpeningCashPaymentAmount(partyId)
        BigDecimal advanceReceived = party.advanceReceived ?: 0.0G
        BigDecimal advanceGiven    = party.advanceGiven    ?: 0.0G
        BigDecimal netAdvance      = advanceReceived - advanceGiven

        if (transactions.empty) {
            BigDecimal netPos = -netAdvance
            return [
                party: party, lastTransactionDate: null,
                totalSales: 0, totalPurchases: 0, salesDue: 0, purchaseDue: 0,
                advanceGiven   : advanceGiven,
                advanceReceived: advanceReceived,
                openingBalance : openingForDisplay,
                finalPayable   : netPos < 0 ? netPos.abs() : 0.0G,
                finalReceivable: netPos > 0 ? netPos : 0.0G,
                isSettled      : netAdvance == 0.0G
            ]
        }

        BigDecimal totalSales     = transactions.findAll { it.type == TransactionType.SALE     }.sum { it.amount }     ?: 0.0G
        BigDecimal totalPurchases = transactions.findAll { it.type == TransactionType.PURCHASE }.sum { it.amount }     ?: 0.0G
        BigDecimal salesPaid      = transactions.findAll { it.type == TransactionType.SALE     }.sum { it.paidAmount } ?: 0.0G
        BigDecimal purchasePaid   = transactions.findAll { it.type == TransactionType.PURCHASE }.sum { it.paidAmount } ?: 0.0G

        BigDecimal salesDue       = totalSales - salesPaid
        BigDecimal purchaseDue    = totalPurchases - purchasePaid
        BigDecimal netPosition    = salesDue - purchaseDue - netAdvance

        return [
            party              : party,
            lastTransactionDate: transactions.sort { it.transactionDate }.last()?.transactionDate,
            totalSales         : totalSales,
            totalPurchases     : totalPurchases,
            salesDue           : salesDue,
            purchaseDue        : purchaseDue,
            advanceGiven       : advanceGiven,
            advanceReceived    : advanceReceived,
            openingBalance     : openingForDisplay,
            finalPayable       : netPosition < 0 ? netPosition.abs() : 0.0,
            finalReceivable    : netPosition > 0 ? netPosition       : 0.0,
            isSettled          : netPosition == 0.0
        ]
    }

    @Transactional(readOnly = true)
    Map getPartyLedger(Long partyId) {
        def transactions = transactionRepository.findByPartyId(partyId)
        // Force-load lazy paymentHistory collection to ensure all entries appear in ledger
        transactions.each { t ->
            t.paymentHistory?.size()
        }
        def cashPayments = cashPaymentRepository.findByPartyIdAndPaymentDateBetween(
            partyId, LocalDate.of(2000, 1, 1), LocalDate.now()
        )

        def entries = []

        cashPayments.each { p ->
            // Skip opening balance from ledger table — show it as separate header
            if (p.paymentMode == PaymentMode.OPENING) return

            // Label based on payment mode
            String label = p.paymentMode == PaymentMode.ADVANCE ?
                (p.type.toString() == 'PAID' ? 'Advance Paid' : 'Advance Received') :
                (p.type.toString() == 'PAID' ? 'Cash Paid' : 'Cash Received')

            def displayMoment = p.createdAt ?: p.paymentDate
            entries << [
                date       : p.paymentDate,
                sortDate   : p.createdAt ?: p.paymentDate,  // Use createdAt for sorting (has full timestamp)
                dateDisplay: formatLedgerDate(displayMoment),
                description: label,
                debit      : p.type.toString() == "PAID"     ? p.amount : 0.0,
                credit     : p.type.toString() == "RECEIVED" ? p.amount : 0.0,
                actualAmount: p.amount,
                advancePaymentType: p.paymentMode == PaymentMode.ADVANCE ? p.type : null,  // PAID vs RECEIVED for advance entries
                isOpening  : false
            ]
        }

        transactions.each { txn ->
            entries << [
                date       : txn.transactionDate,
                sortDate   : txn.transactionDate,  // For consistent sorting
                dateDisplay: formatLedgerDate(txn.transactionDate),
                description: "${txn.type} – ${txn.product.name}",
                debit      : txn.type == TransactionType.SALE     ? txn.amount : 0.0,
                credit     : txn.type == TransactionType.PURCHASE ? txn.amount : 0.0,
                isOpening  : false
            ]

            txn.paymentHistory?.each { p ->
                boolean isAdvance = p.paymentMode == PaymentMode.ADVANCE
                BigDecimal pDebit  = 0.0
                BigDecimal pCredit = 0.0
                BigDecimal actualAmount = p.amount  // Track actual amount for calculations

                String pDescription = p.remarks ?: "Payment"
                if (isAdvance) {
                    pDescription = "Advance Adjusted"
                    // Advance adjustment: show in Dr/Cr based on transaction type
                    // SALE: advance reduces payable → show in Dr
                    // PURCHASE: advance reduces receivable → show in Cr
                    if (txn.type == TransactionType.SALE) pDebit  = p.amount
                    else                                  pCredit = p.amount
                } else {
                    // Regular payment: SALE → Credit (payment received), PURCHASE → Debit (payment made)
                    if (txn.type == TransactionType.PURCHASE) pDebit  = p.amount
                    else                                      pCredit = p.amount
                }

                // Use transaction's timestamp for payment entries (ensures correct chronological order)
                def pDisplayMoment = p.createdAt ?: txn.transactionDate
                entries << [
                    date       : txn.transactionDate,  // Use txn timestamp, not payment date
                    sortDate   : p.createdAt ?: txn.transactionDate,  // Use createdAt for full timestamp ordering
                    dateDisplay: formatLedgerDate(pDisplayMoment),
                    description: pDescription,
                    debit      : pDebit,
                    credit     : pCredit,
                    actualAmount: actualAmount,  // Store actual amount for invoice/advance calculations
                    advancePaymentType: null,  // PaymentHistory has no type field; only CashPayment has it
                    isOpening  : false
                ]
            }
        }

        // Sort by full datetime, using sortDate when available (includes full timestamps for CashPayments)
        entries = entries.sort { entry ->
            def dateToSort = entry.sortDate ?: entry.date
            if (dateToSort == null) {
                // Opening balance goes first
                java.time.LocalDateTime.of(java.time.LocalDate.of(1900, 1, 1), java.time.LocalTime.MIDNIGHT)
            } else if (dateToSort instanceof java.time.LocalDateTime) {
                dateToSort
            } else {
                // LocalDate: convert to LocalDateTime at start of day
                ((java.time.LocalDate) dateToSort).atStartOfDay()
            }
        }

        // Standard accounting summary: opening balance, current total, closing balance
        BigDecimal openingBalanceAmount = (cashPayments.find { it.paymentMode == PaymentMode.OPENING }?.type == PaymentType.RECEIVED
            ? -(cashPayments.find { it.paymentMode == PaymentMode.OPENING }?.amount ?: 0.0G)
            : (cashPayments.find { it.paymentMode == PaymentMode.OPENING }?.amount ?: 0.0G))

        // Add opening balance as first ledger entry if it exists
        if (openingBalanceAmount != 0.0) {
            def openingPaymentType = cashPayments.find { it.paymentMode == PaymentMode.OPENING }?.type
            entries.add(0, [
                date       : null,
                sortDate   : java.time.LocalDateTime.of(java.time.LocalDate.of(1900, 1, 1), java.time.LocalTime.MIDNIGHT),
                dateDisplay: 'Opening',
                description: 'Opening Advance',
                debit      : openingBalanceAmount > 0 ? openingBalanceAmount : 0.0,
                credit     : openingBalanceAmount < 0 ? openingBalanceAmount.abs() : 0.0,
                isOpening  : true,
                invoiceDue : 0.0,
                advance    : openingBalanceAmount.abs(),
                advancePaymentType: openingPaymentType  // Color code opening advance by type
            ])
        }

        // Calculate invoice due and advance remaining at each step
        BigDecimal cumulativeInvoice = 0.0
        BigDecimal currentAdvance = openingBalanceAmount.abs()
        // Track the type of advance (RECEIVED=red liability, PAID=green asset) for consistent color coding
        def advanceType = cashPayments.find { it.paymentMode == PaymentMode.OPENING }?.type


        entries.each { e ->
            // Invoice Due: accumulate from transactions and payments
            String desc = e.description?.trim()

            if (e.isOpening || desc == 'Opening Advance' || desc?.startsWith('Opening')) {
                // Opening balance is shown separately; does NOT contribute to outstanding invoice
                e.invoiceDue = 0.0
            } else if (desc == 'Advance Adjusted') {
                // Advance adjustment reduces both invoice due and advance balance
                BigDecimal advanceAmount = (e.actualAmount ?: 0.0)
                cumulativeInvoice -= advanceAmount
                e.invoiceDue = cumulativeInvoice.max(0.0G)
                currentAdvance -= advanceAmount
            } else if (desc?.toLowerCase().contains('payment') || desc?.toLowerCase().contains('cash') || desc?.toLowerCase().contains('paid') || desc?.toLowerCase().contains('received')) {
                // Cash/cheque/online payments reduce invoice due
                BigDecimal paymentAmount = (e.actualAmount ?: e.debit ?: 0.0)
                cumulativeInvoice -= paymentAmount
                e.invoiceDue = cumulativeInvoice.max(0.0G)
            } else if (desc?.contains('PURCHASE') || desc?.contains('SALE') || desc?.contains('–')) {
                // Transaction entries: PURCHASE or SALE
                BigDecimal transactionAmount = (e.debit > 0 ? e.debit : e.credit) ?: 0.0
                cumulativeInvoice += transactionAmount
                e.invoiceDue = cumulativeInvoice.max(0.0G)
            } else {
                // Unknown entry type - log for debugging
                e.invoiceDue = cumulativeInvoice.max(0.0G)
            }

            // Propagate opening advance type to all subsequent entries
            if (e.advancePaymentType == null && advanceType != null) e.advancePaymentType = advanceType
            e.advance = currentAdvance.max(0.0G)
        }

        // Calculate advance used (from transaction payment history)
        BigDecimal advanceUsed = ((transactions.sum { t ->
            t.paymentHistory?.findAll { it.paymentMode == PaymentMode.ADVANCE }?.sum { it.amount } ?: 0.0G
        } ?: 0.0G) as BigDecimal)
        BigDecimal advanceRemaining = (openingBalanceAmount.abs() - advanceUsed).max(0.0G)

        return [
            entries: entries,
            summary: [
                openingBalance   : openingBalanceAmount,
                advanceUsed      : advanceUsed,
                advanceRemaining : advanceRemaining
            ]
        ]
    }

    boolean hasOpeningBalance(Long partyId) {
        cashPaymentRepository.findByPartyId(partyId).any { it.paymentMode == PaymentMode.OPENING }
    }

    Map getPartyLimitStatus(Long partyId, PartyDTO party) {
        return [
            party: party,
            advanceStatus: [
                current: party.advanceReceived ?: 0.0G,
                limit: party.advanceLimit,
                headroom: party.advanceHeadroom,
                percentUsed: party.advanceLimit > 0 ?
                    (party.advanceReceived ?: 0.0G).divide(party.advanceLimit, 6, BigDecimal.ROUND_HALF_UP).multiply(100G).setScale(1, BigDecimal.ROUND_HALF_UP) : 0
            ],
            creditStatus: [
                current: party.currentBalance > 0 ? party.currentBalance : 0,
                limit: party.creditLimit,
                headroom: party.creditHeadroom,
                percentUsed: party.creditLimit > 0 ?
                    party.currentBalance.divide(party.creditLimit, 6, BigDecimal.ROUND_HALF_UP).multiply(100G).setScale(1, BigDecimal.ROUND_HALF_UP) : 0
            ]
        ]
    }

    private static final DateTimeFormatter LEDGER_DATETIME = DateTimeFormatter.ofPattern("dd MMM yyyy HH:mm:ss")
    private static final DateTimeFormatter LEDGER_DATE = DateTimeFormatter.ofPattern("dd MMM yyyy")

    private String formatLedgerDate(date) {
        date instanceof LocalDateTime ? LEDGER_DATETIME.format(date) : LEDGER_DATE.format(date)
    }

    private BigDecimal readOpeningCashPaymentAmount(Long partyId) {
        def payment = cashPaymentRepository.findByPartyId(partyId)
            .find { it.paymentMode == PaymentMode.OPENING }
        if (!payment) return 0.0
        // Form-label semantics: RECEIVED (they paid us advance) → we owe them goods → negative.
        // PAID (we paid them advance) → they owe us goods → positive.
        return payment.type == PaymentType.RECEIVED ? -payment.amount : payment.amount
    }

    Map getAdvanceSummary(Long partyId, String transactionType = null) {
        def party = partyRepository.findById(partyId)
            .orElseThrow { new InvalidPartyException("Party not found: $partyId") }
        BigDecimal openingBalance = readOpeningCashPaymentAmount(partyId)
        BigDecimal totalAdvancePosition = party.advanceBalance ?: 0.0G
        BigDecimal liveAdvance = totalAdvancePosition + openingBalance
        BigDecimal usableAdvance = transactionType ?
            advanceBalanceCalculator.calculateUsableAdvance(party, transactionType) : 0.0

        return [
            party                  : party,
            openingBalance         : openingBalance,
            liveAdvance            : liveAdvance,
            totalAdvancePosition   : totalAdvancePosition,
            usableAdvance          : usableAdvance,
            summary                : [
                "Opening Balance"   : openingBalance,
                "Live Advances"     : liveAdvance,
                "Total Position"    : totalAdvancePosition,
                "Available for New" : usableAdvance
            ]
        ]
    }
}
