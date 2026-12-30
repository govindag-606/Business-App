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
        def party = partyRepository.findById(partyId).orElse(null)
        def transactions = transactionRepository.findByPartyId(partyId)
        // Force-load lazy paymentHistory collection to ensure all entries appear in ledger
        transactions.each { t ->
            t.paymentHistory?.size()
        }
        def cashPayments = cashPaymentRepository.findByPartyIdAndPaymentDateBetween(
            partyId, LocalDate.of(2000, 1, 1), LocalDate.now()
        )
        def openingCashPayment = cashPayments.find { it.paymentMode == PaymentMode.OPENING }

        def entries = []

        cashPayments.each { p ->
            // Skip opening balance from ledger table — show it as separate header
            if (p.paymentMode == PaymentMode.OPENING) return

            boolean isAdvance = p.paymentMode == PaymentMode.ADVANCE
            String label = isAdvance ?
                (p.type == PaymentType.PAID ? 'Advance Paid' : 'Advance Received') :
                (p.type == PaymentType.PAID ? 'Cash Paid' : 'Cash Received')

            def displayMoment = p.createdAt ?: p.paymentDate
            entries << [
                entryKind  : isAdvance ? 'advance-cash' : 'cash-payment',
                date       : p.paymentDate,
                sortDate   : p.createdAt ?: p.paymentDate,
                dateDisplay: formatLedgerDate(displayMoment),
                description: label,
                debit      : p.type == PaymentType.PAID     ? p.amount : 0.0G,
                credit     : p.type == PaymentType.RECEIVED ? p.amount : 0.0G,
                actualAmount: p.amount,
                advancePaymentType: isAdvance ? p.type : null,
                isOpening  : false
            ]
        }

        transactions.each { txn ->
            entries << [
                entryKind  : 'transaction',
                date       : txn.transactionDate,
                sortDate   : txn.transactionDate,
                dateDisplay: formatLedgerDate(txn.transactionDate),
                description: "${txn.type} – ${txn.product.name}",
                debit      : txn.type == TransactionType.SALE     ? txn.amount : 0.0G,
                credit     : txn.type == TransactionType.PURCHASE ? txn.amount : 0.0G,
                isOpening  : false
            ]

            txn.paymentHistory?.each { p ->
                boolean isAdvance = p.paymentMode == PaymentMode.ADVANCE
                BigDecimal pDebit  = 0.0G
                BigDecimal pCredit = 0.0G

                String pDescription = p.remarks ?: "Payment"
                if (isAdvance) {
                    pDescription = "Advance Adjusted"
                    // Advance adjustment sits on the same side as the opening balance:
                    // RECEIVED (Cr side) → Cr; PAID (Dr side) → Dr.
                    if (openingCashPayment?.type == PaymentType.RECEIVED) pCredit = p.amount
                    else                                                   pDebit  = p.amount
                } else {
                    // Regular payment: SALE → Credit (payment received), PURCHASE → Debit (payment made)
                    if (txn.type == TransactionType.PURCHASE) pDebit  = p.amount
                    else                                      pCredit = p.amount
                }

                def pDisplayMoment = p.createdAt ?: txn.transactionDate
                entries << [
                    entryKind  : isAdvance ? 'advance-adjusted' : 'transaction-payment',
                    date       : txn.transactionDate,
                    sortDate   : p.createdAt ?: txn.transactionDate,
                    dateDisplay: formatLedgerDate(pDisplayMoment),
                    description: pDescription,
                    debit      : pDebit,
                    credit     : pCredit,
                    actualAmount: p.amount,
                    advancePaymentType: null,
                    isOpening  : false
                ]
            }
        }

        entries = entries.sort { entry ->
            def dateToSort = entry.sortDate ?: entry.date
            if (dateToSort == null) {
                LocalDateTime.of(LocalDate.of(1900, 1, 1), java.time.LocalTime.MIDNIGHT)
            } else if (dateToSort instanceof LocalDateTime) {
                dateToSort
            } else {
                ((LocalDate) dateToSort).atStartOfDay()
            }
        }

        BigDecimal openingBalanceAmount = openingCashPayment?.type == PaymentType.RECEIVED
            ? -(openingCashPayment.amount ?: 0.0G)
            : (openingCashPayment?.amount ?: 0.0G)

        BigDecimal cumulativeInvoice = 0.0G
        BigDecimal currentAdvance = openingBalanceAmount.abs()
        // Signed net position: +ve = they owe us (Dr), -ve = we owe them (Cr).
        BigDecimal runningBalance = openingBalanceAmount

        entries.each { e ->
            // Route by structural kind, not description text — a product named "Cashew"
            // would otherwise match .contains('cash') and land in the wrong branch.
            switch (e.entryKind) {
                case 'transaction':
                    BigDecimal amt = ((e.debit > 0 ? e.debit : e.credit) ?: 0.0G) as BigDecimal
                    cumulativeInvoice += amt
                    break
                case 'advance-adjusted':
                    BigDecimal amt = (e.actualAmount ?: 0.0G) as BigDecimal
                    cumulativeInvoice -= amt
                    currentAdvance   -= amt
                    break
                case 'transaction-payment':
                case 'cash-payment':
                case 'advance-cash':
                    BigDecimal amt = (e.actualAmount ?: e.debit ?: e.credit ?: 0.0G) as BigDecimal
                    cumulativeInvoice -= amt
                    break
                default:
                    break
            }
            // Applying an advance moves no money: it was counted when received or paid.
            if (e.entryKind != 'advance-adjusted') {
                runningBalance += (e.debit ?: 0.0G) - (e.credit ?: 0.0G)
            }
            e.runningBalance = runningBalance.setScale(2, java.math.RoundingMode.HALF_UP)
            e.invoiceDue = cumulativeInvoice.max(0.0G)
            e.advance    = currentAdvance.max(0.0G)

            if (e.isOpening) {
                e.rowClass = 'table-light fw-bold border-top border-bottom'
            } else if (e.advancePaymentType != null) {
                e.rowClass = e.advancePaymentType == PaymentType.RECEIVED ? 'table-danger' : 'table-success'
            } else {
                e.rowClass = ''
            }
        }

        BigDecimal advanceUsed = ((transactions.sum { t ->
            t.paymentHistory?.findAll { it.paymentMode == PaymentMode.ADVANCE }?.sum { it.amount } ?: 0.0G
        } ?: 0.0G) as BigDecimal)

        // Signed net so the CSS class reflects the *current* direction, not opening's.
        // Positive = we owe party (received > given) → red; negative → green.
        BigDecimal advanceNet       = (party?.advanceReceived ?: 0.0G) - (party?.advanceGiven ?: 0.0G)
        BigDecimal advanceRemaining = advanceNet.abs()

        return [
            entries: entries,
            summary: [
                openingBalance     : openingBalanceAmount,
                openingBalanceClass: openingBalanceAmount < 0 ? 'text-danger' : 'text-success',
                advanceUsed        : advanceUsed,
                advanceRemaining   : advanceRemaining,
                advanceBalanceClass: advanceNet > 0 ? 'text-danger' : 'text-success'
            ]
        ]
    }

    boolean hasOpeningBalance(Long partyId) {
        cashPaymentRepository.findByPartyId(partyId).any { it.paymentMode == PaymentMode.OPENING }
    }

    private static final DateTimeFormatter LEDGER_DATETIME = DateTimeFormatter.ofPattern("dd MMM yyyy HH:mm:ss")
    private static final DateTimeFormatter LEDGER_DATE = DateTimeFormatter.ofPattern("dd MMM yyyy")

    private String formatLedgerDate(date) {
        date instanceof LocalDateTime ? LEDGER_DATETIME.format(date) : LEDGER_DATE.format(date)
    }

    BigDecimal getOpeningBalance(Long partyId) {
        readOpeningCashPaymentAmount(partyId)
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
