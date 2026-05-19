package com.trading.app.service

import com.trading.app.entity.CashPayment
import com.trading.app.entity.Party
import com.trading.app.entity.PaymentType
import com.trading.app.repository.CashPaymentRepository
import com.trading.app.repository.PartyRepository
import com.trading.app.repository.TransactionRepository
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate

@Service
@Transactional
class PartyService {

    @Autowired PartyRepository       partyRepository
    @Autowired TransactionRepository transactionRepository
    @Autowired CashPaymentRepository cashPaymentRepository
    @Autowired CashPaymentService    cashPaymentService

    // ─── CRUD ────────────────────────────────────────────────────────────────

    Party createParty(Party party) {
        BigDecimal openingBal = party.openingBalance ?: 0.0

        def saved = partyRepository.save(party)

        // Convert opening balance to CashPayment record for audit trail
        if (openingBal != 0.0) {
            createOpeningBalanceCashPayment(saved, openingBal)
            saved.openingBalance = 0.0
            saved = partyRepository.save(saved)
        }

        recalculatePartyBalance(saved.id)
        return getById(saved.id)
    }

    Party getById(Long id) {
        partyRepository.findById(id).orElseThrow { new RuntimeException("Party not found: $id") }
    }

    List<Party> getAllParties() {
        partyRepository.findAll()
    }

    Party updateParty(Long id, Party details) {
        def party = getById(id)
        BigDecimal newOpeningBal = details.openingBalance ?: 0.0

        party.name           = details.name
        party.contactPerson  = details.contactPerson
        party.phone          = details.phone
        party.address        = details.address
        party.type           = details.type
        party.lastUpdated    = new Date()

        // Handle opening balance changes
        if (newOpeningBal != 0.0) {
            // Delete old opening balance CashPayment if it exists
            deleteOpeningBalanceCashPayment(party)
            // Create new one with updated amount
            createOpeningBalanceCashPayment(party, newOpeningBal)
            party.openingBalance = 0.0
        } else {
            // If setting to zero, remove any opening balance CashPayment
            deleteOpeningBalanceCashPayment(party)
            party.openingBalance = 0.0
        }

        partyRepository.save(party)
        recalculatePartyBalance(id)
        return getById(id)
    }

    // ─── BALANCE ─────────────────────────────────────────────────────────────

    BigDecimal getAdvanceBalance(Long partyId) {
        partyRepository.findById(partyId).map { it.advanceBalance ?: 0.0 }.orElse(0.0)
    }

    void recalculatePartyBalance(Long partyId) {
        def party = getById(partyId)

        def transactions   = transactionRepository.findByPartyId(party.id)
        BigDecimal purchaseDue = transactions.findAll { it.type == "PURCHASE" }.sum { it.dueAmount } ?: 0.0
        BigDecimal saleDue     = transactions.findAll { it.type == "SALE"     }.sum { it.dueAmount } ?: 0.0

        // Note: Opening balance is now recorded as CashPayment, not stored separately
        // currentBalance only reflects transaction dues (purchase/sale)
        if (party.type == "SUPPLIER") {
            party.currentBalance = -purchaseDue  // Negative = we owe them
        } else if (party.type == "BUYER") {
            party.currentBalance = saleDue       // Positive = they owe us
        } else { // BOTH
            party.currentBalance = saleDue - purchaseDue
        }

        party.lastUpdated = new Date()
        partyRepository.save(party)
    }

    // ─── SUMMARY & LEDGER ────────────────────────────────────────────────────

    Map calculateNetPosition(Long partyId) {
        def party        = getById(partyId)
        def transactions = transactionRepository.findByPartyIdAndTransactionDateBetween(
            partyId, LocalDate.now().minusDays(30), LocalDate.now()
        )

        BigDecimal purchaseTotal = transactions.findAll { it.type == "PURCHASE" }.sum { it.amount }       ?: 0.0
        BigDecimal saleTotal     = transactions.findAll { it.type == "SALE"     }.sum { it.amount }       ?: 0.0
        BigDecimal purchasePaid  = transactions.findAll { it.type == "PURCHASE" }.sum { it.paidAmount }   ?: 0.0
        BigDecimal salePaid      = transactions.findAll { it.type == "SALE"     }.sum { it.paidAmount }   ?: 0.0

        BigDecimal netOutstanding = party.type == "SUPPLIER" ? (purchaseTotal - purchasePaid)
                                  : party.type == "BUYER"    ? (saleTotal     - salePaid)
                                  : (saleTotal - salePaid) - (purchaseTotal - purchasePaid)

        return [
            party           : party,
            purchaseTotal   : purchaseTotal,
            saleTotal       : saleTotal,
            purchasePaid    : purchasePaid,
            salePaid        : salePaid,
            netOutstanding  : netOutstanding,
            advanceBalance  : party.advanceBalance ?: 0.0,
            transactionCount: transactions.size()
        ]
    }

    Map getPartySummary(Long partyId) {
        def party = getById(partyId)
        def transactions = transactionRepository.findByPartyId(party.id)

        if (transactions.empty) {
            BigDecimal adv = party.advanceBalance ?: 0.0
            return [
                party: party, lastTransactionDate: null,
                totalSales: 0, totalPurchases: 0, salesDue: 0, purchaseDue: 0,
                advanceGiven  : adv < 0 ? adv.abs() : 0.0,
                advanceReceived: adv > 0 ? adv : 0.0,
                finalPayable  : adv < 0 ? adv.abs() : 0.0,
                finalReceivable: adv > 0 ? adv : 0.0,
                isSettled     : (adv == 0.0)
            ]
        }

        BigDecimal totalSales     = transactions.findAll { it.type == "SALE"     }.sum { it.amount }     ?: 0.0
        BigDecimal totalPurchases = transactions.findAll { it.type == "PURCHASE" }.sum { it.amount }     ?: 0.0
        BigDecimal salesPaid      = transactions.findAll { it.type == "SALE"     }.sum { it.paidAmount } ?: 0.0
        BigDecimal purchasePaid   = transactions.findAll { it.type == "PURCHASE" }.sum { it.paidAmount } ?: 0.0

        BigDecimal salesDue       = totalSales - salesPaid
        BigDecimal purchaseDue    = totalPurchases - purchasePaid
        BigDecimal advanceGiven   = party.advanceBalance < 0 ? party.advanceBalance.abs() : 0.0
        BigDecimal advanceReceived = party.advanceBalance > 0 ? party.advanceBalance      : 0.0

        BigDecimal netPosition = salesDue - purchaseDue - party.advanceBalance

        return [
            party              : party,
            lastTransactionDate: transactions.sort { it.transactionDate }.last()?.transactionDate,
            totalSales         : totalSales,
            totalPurchases     : totalPurchases,
            salesDue           : salesDue,
            purchaseDue        : purchaseDue,
            advanceGiven       : advanceGiven,
            advanceReceived    : advanceReceived,
            finalPayable       : netPosition < 0 ? netPosition.abs() : 0.0,
            finalReceivable    : netPosition > 0 ? netPosition       : 0.0,
            isSettled          : netPosition == 0.0
        ]
    }

    Map getPartyLedger(Long partyId) {
        def party        = getById(partyId)
        def transactions = transactionRepository.findByPartyId(partyId)
        def cashPayments = cashPaymentRepository.findByPartyIdAndPaymentDateBetween(
            partyId, LocalDate.of(2000, 1, 1), LocalDate.now()
        )

        def entries = []

        // Cash payment entries (includes opening balance as OPENING mode payment)
        cashPayments.each { p ->
            String label = p.paymentMode == "OPENING" ? "Opening Balance"
                         : p.type.toString() == 'PAID' ? 'Cash Paid'
                         : 'Cash Received'
            entries << [
                date       : p.paymentDate,
                description: label,
                debit      : p.type.toString() == "PAID"     ? p.amount : 0.0,
                credit     : p.type.toString() == "RECEIVED" ? p.amount : 0.0,
                isOpening  : p.paymentMode == "OPENING"
            ]
        }

        // Transaction entries + payment sub-entries
        transactions.each { txn ->
            entries << [
                date       : txn.transactionDate,
                description: "${txn.type} – ${txn.product.name}",
                debit      : txn.type == "SALE"     ? txn.amount : 0.0,
                credit     : txn.type == "PURCHASE" ? txn.amount : 0.0,
                isOpening  : false
            ]

            txn.paymentHistory?.each { p ->
                boolean isAdvance = p.paymentMode == "ADVANCE"
                BigDecimal pDebit  = 0.0
                BigDecimal pCredit = 0.0

                if (isAdvance) {
                    // Advance adjustment — opposite direction to the transaction
                    if (txn.type == "PURCHASE") pCredit = p.amount
                    else                        pDebit  = p.amount
                } else {
                    // Cash payment
                    if (txn.type == "PURCHASE") pDebit  = p.amount
                    else                        pCredit = p.amount
                }

                entries << [
                    date       : p.paymentDate,
                    description: p.remarks ?: "Payment",
                    debit      : pDebit,
                    credit     : pCredit,
                    isOpening  : false
                ]
            }
        }

        // Sort: opening entry first (date 1900), then by actual date
        entries = entries.sort { it.date }

        // Running balance
        BigDecimal balance = 0.0
        entries.each { e ->
            balance += (e.debit  ?: 0.0)
            balance -= (e.credit ?: 0.0)
            e.balance = balance
        }

        return [party: party, entries: entries]
    }

    // ─── HELPER: Opening Balance as CashPayment ──────────────────────────────

    private void createOpeningBalanceCashPayment(Party party, BigDecimal amount) {
        if (!amount || amount == 0.0) return

        PaymentType type = amount > 0 ? PaymentType.RECEIVED : PaymentType.PAID
        BigDecimal absAmount = amount.abs()

        def payment = new CashPayment(
            party          : party,
            type           : type,
            amount         : absAmount,
            paymentDate    : LocalDate.now(),
            paymentMode    : "OPENING",
            description    : "Opening Balance",
            remarks        : "Opening Balance Entry"
        )

        cashPaymentRepository.save(payment)

        // Update advanceBalance: opening balance functions like a pre-app cash payment
        String txnType = (type == PaymentType.RECEIVED) ? "SALE" : "PURCHASE"
        cashPaymentService.adjustAdvanceBalance(party, txnType, absAmount, false)
    }

    private void deleteOpeningBalanceCashPayment(Party party) {
        def payments = cashPaymentRepository.findByPartyId(party.id)
        payments.findAll { it.description == "Opening Balance" && it.paymentMode == "OPENING" }.each { payment ->
            // Reverse the advance balance adjustment before deleting
            String txnType = (payment.type == PaymentType.RECEIVED) ? "SALE" : "PURCHASE"
            cashPaymentService.adjustAdvanceBalance(party, txnType, payment.amount, false, true)  // isReversal=true
            cashPaymentRepository.delete(payment)
        }
    }
}
