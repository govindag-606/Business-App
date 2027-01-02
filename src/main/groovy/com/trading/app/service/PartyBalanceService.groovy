package com.trading.app.service

import com.trading.app.dto.PartyDTO
import com.trading.app.entity.ledger.NoteType
import com.trading.app.entity.ledger.PaymentMode
import com.trading.app.entity.ledger.PaymentType
import com.trading.app.entity.ledger.TransactionType
import com.trading.app.entity.party.Party
import com.trading.app.exception.InvalidPartyException
import com.trading.app.repository.CashPaymentRepository
import com.trading.app.repository.PartyRepository
import com.trading.app.repository.TransactionRepository
import com.trading.app.util.Inr
import groovy.transform.PackageScope
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

import java.time.LocalDate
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

    /** The party with its balance worked out from its bills as they are now. Writes nothing, so pages opened at once never wait for each other. */
    @Transactional(readOnly = true)
    PartyDTO withFreshBalance(Party party) {
        return new PartyDTO(party).tap { currentBalance = balanceCalculator.balanceOf(party, transactionRepository.findByPartyId(party.id)) }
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

        BigDecimal totalSales     = transactions.findAll { it.type == TransactionType.SALE     }.sum { it.amount }     ?: 0.0G
        BigDecimal totalPurchases = transactions.findAll { it.type == TransactionType.PURCHASE }.sum { it.amount }     ?: 0.0G
        BigDecimal salesPaid      = transactions.findAll { it.type == TransactionType.SALE     }.sum { it.paidAmount } ?: 0.0G
        BigDecimal purchasePaid   = transactions.findAll { it.type == TransactionType.PURCHASE }.sum { it.paidAmount } ?: 0.0G

        def notes = balanceCalculator.noteRepository?.findByPartyIdOrderByNoteDateAscIdAsc(partyId) ?: []
        BigDecimal creditNotes    = notes.findAll { it.noteType == NoteType.CREDIT }.sum { it.amount } ?: 0.0G
        BigDecimal debitNotes     = notes.findAll { it.noteType == NoteType.DEBIT }.sum { it.amount } ?: 0.0G

        BigDecimal salesDue       = totalSales - salesPaid - creditNotes
        BigDecimal purchaseDue    = totalPurchases - purchasePaid - debitNotes
        BigDecimal netPosition    = salesDue - purchaseDue - netAdvance

        return [
            party              : party,
            lastTransactionDate: transactions*.transactionDate.max(),
            totalSales         : totalSales,
            totalPurchases     : totalPurchases,
            salesDue           : salesDue,
            purchaseDue        : purchaseDue,
            creditNotes        : creditNotes,
            debitNotes         : debitNotes,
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
        def cashPayments = cashPaymentRepository.findByPartyIdAndPaymentDateBetween(
            partyId, LocalDate.of(2000, 1, 1), LocalDate.now()
        )
        def entries = []
        // Each line carries the date of the event, like its voucher, never the time it was typed.
        def add = { LocalDate date, int order, Long id, String description, BigDecimal debit, BigDecimal credit ->
            entries << [date: date, order: order, id: id, dateDisplay: LEDGER_DATE.format(date), description: description, debit: debit, credit: credit]
        }

        // The opening balance is shown above the table, not as a line.
        cashPayments.findAll { it.paymentMode != PaymentMode.OPENING }.each { p ->
            boolean paid = p.type == PaymentType.PAID
            add(p.paymentDate, 2, p.id, paid ? 'Cash Paid' : 'Cash Received', paid ? p.amount : 0.0G, paid ? 0.0G : p.amount)
        }
        balanceCalculator.noteRepository?.findByPartyIdOrderByNoteDateAscIdAsc(partyId)?.each { n ->
            boolean credit = n.noteType == NoteType.CREDIT
            add(n.noteDate, 3, n.id, "${credit ? 'Credit' : 'Debit'} note ${n.noteNumber} – ${n.reason}", credit ? 0.0G : n.amount, credit ? n.amount : 0.0G)
        }
        transactions.each { txn ->
            boolean sale = txn.type == TransactionType.SALE
            add(txn.transactionDate.toLocalDate(), 0, txn.id, "${txn.type} – ${txn.product.name}${txn.cancelledAt ? ' (cancelled)' : ''}", sale ? txn.amount : 0.0G, sale ? 0.0G : txn.amount)
            txn.paymentHistory?.each { p ->
                if (p.paymentMode == PaymentMode.ADVANCE) {
                    // No money moves here: it was counted when received or paid.
                    add(p.paymentDate, 4, p.id, "Advance of ₹${new Inr().fmt(p.amount)} used on the bill of ${txn.product.name}", 0.0G, 0.0G)
                } else {
                    add(p.paymentDate, 1, p.id, p.remarks ?: 'Payment', sale ? 0.0G : p.amount, sale ? p.amount : 0.0G)
                }
            }
        }
        entries.sort { x, y -> x.date <=> y.date ?: x.order <=> y.order ?: x.id <=> y.id }

        // Signed: more than 0 = they owe us (Dr), less than 0 = we owe them (Cr).
        BigDecimal openingBalance = readOpeningCashPaymentAmount(partyId)
        BigDecimal balance = openingBalance
        entries.each { e ->
            balance += e.debit - e.credit
            e.runningBalance = balance.setScale(2, java.math.RoundingMode.HALF_UP)
        }
        return [
            entries: entries,
            summary: [
                openingBalance: openingBalance,
                billsDue      : party ? balanceCalculator.balanceOf(party, transactions) : 0.0G,
                advance       : (party?.advanceGiven ?: 0.0G) - (party?.advanceReceived ?: 0.0G),
                balance       : balance
            ]
        ]
    }

    boolean hasOpeningBalance(Long partyId) {
        cashPaymentRepository.findByPartyId(partyId).any { it.paymentMode == PaymentMode.OPENING }
    }

    private static final DateTimeFormatter LEDGER_DATE = DateTimeFormatter.ofPattern("dd MMM yyyy")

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
