package com.trading.app.service

import com.trading.app.entity.Party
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

    // ─── CRUD ────────────────────────────────────────────────────────────────

    Party createParty(Party party) {
        def saved = partyRepository.save(party)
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
        party.name           = details.name
        party.contactPerson  = details.contactPerson
        party.phone          = details.phone
        party.address        = details.address
        party.type           = details.type
        party.openingBalance = details.openingBalance ?: 0.0
        party.lastUpdated    = new Date()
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
        BigDecimal ob = party.openingBalance ?: 0.0

        if (party.type == 'CASH_PARTY') {
            // No stock transactions — balance is derived entirely from CashPayments.
            // PAID (we gave them) → currentBalance +; RECEIVED (they gave us) → currentBalance -
            def payments     = cashPaymentRepository.findByPartyId(party.id)
            BigDecimal paid  = payments.findAll { it.type.toString() == "PAID"     }.sum { it.amount } ?: 0.0
            BigDecimal recvd = payments.findAll { it.type.toString() == "RECEIVED" }.sum { it.amount } ?: 0.0
            party.currentBalance = ob + paid - recvd
        } else {
            def transactions   = transactionRepository.findByPartyId(party.id)
            BigDecimal purchaseDue = transactions.findAll { it.type == "PURCHASE" }.sum { it.dueAmount } ?: 0.0
            BigDecimal saleDue     = transactions.findAll { it.type == "SALE"     }.sum { it.dueAmount } ?: 0.0

            if (party.type == "SUPPLIER") {
                party.currentBalance = purchaseDue - ob
            } else if (party.type == "BUYER") {
                party.currentBalance = saleDue + ob
            } else { // BOTH
                party.currentBalance = saleDue - purchaseDue + ob
            }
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

        // Cash-only party — skip all stock metrics
        if (party.type == 'CASH_PARTY') {
            BigDecimal balance = party.currentBalance ?: 0.0
            def lastPayment = cashPaymentRepository.findByPartyId(party.id)
                .max { it.paymentDate }
            return [
                party           : party,
                isCashParty     : true,
                cashBalance     : balance,
                lastTransactionDate: lastPayment?.paymentDate,
                totalSales: 0, totalPurchases: 0, salesDue: 0, purchaseDue: 0,
                advanceGiven: 0, advanceReceived: 0,
                openingBalance  : party.openingBalance ?: 0.0,
                finalPayable    : balance < 0 ? balance.abs() : 0.0,
                finalReceivable : balance > 0 ? balance       : 0.0,
                isSettled       : (balance == 0.0)
            ]
        }

        def transactions = transactionRepository.findByPartyId(party.id)

        if (transactions.empty) {
            BigDecimal ob = party.openingBalance ?: 0.0
            BigDecimal adv = party.advanceBalance ?: 0.0
            BigDecimal netPos = ob - adv
            return [
                party: party, lastTransactionDate: null,
                totalSales: 0, totalPurchases: 0, salesDue: 0, purchaseDue: 0,
                advanceGiven  : adv < 0 ? adv.abs() : 0.0,
                advanceReceived: adv > 0 ? adv : 0.0,
                openingBalance: ob,
                finalPayable  : netPos < 0 ? netPos.abs() : 0.0,
                finalReceivable: netPos > 0 ? netPos : 0.0,
                isSettled     : (ob == 0.0 && adv == 0.0)
            ]
        }

        BigDecimal totalSales     = transactions.findAll { it.type == "SALE"     }.sum { it.amount }     ?: 0.0
        BigDecimal totalPurchases = transactions.findAll { it.type == "PURCHASE" }.sum { it.amount }     ?: 0.0
        BigDecimal salesPaid      = transactions.findAll { it.type == "SALE"     }.sum { it.paidAmount } ?: 0.0
        BigDecimal purchasePaid   = transactions.findAll { it.type == "PURCHASE" }.sum { it.paidAmount } ?: 0.0

        BigDecimal salesDue       = totalSales - salesPaid
        BigDecimal purchaseDue    = totalPurchases - purchasePaid
        BigDecimal openingBalance = party.openingBalance ?: 0.0
        BigDecimal advanceGiven   = party.advanceBalance < 0 ? party.advanceBalance.abs() : 0.0
        BigDecimal advanceReceived = party.advanceBalance > 0 ? party.advanceBalance      : 0.0

        BigDecimal netPosition = salesDue - purchaseDue - party.advanceBalance + openingBalance

        return [
            party              : party,
            lastTransactionDate: transactions.sort { it.transactionDate }.last()?.transactionDate,
            totalSales         : totalSales,
            totalPurchases     : totalPurchases,
            salesDue           : salesDue,
            purchaseDue        : purchaseDue,
            advanceGiven       : advanceGiven,
            advanceReceived    : advanceReceived,
            openingBalance     : openingBalance,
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

        // Opening balance — always first
        BigDecimal ob = party.openingBalance ?: 0.0
        if (ob != 0.0) {
            entries << [
                date       : LocalDate.of(1900, 1, 1),
                description: "Opening Balance",
                debit      : ob > 0 ? ob : 0.0,
                credit     : ob < 0 ? ob.abs() : 0.0,
                isOpening  : true
            ]
        }

        // Cash entries (advance for stock parties, running ledger for CASH_PARTY)
        cashPayments.each { p ->
            String label = party.type == 'CASH_PARTY'
                ? (p.type.toString() == 'PAID' ? 'Cash Paid' : 'Cash Received')
                : "Advance ${p.type}"
            entries << [
                date       : p.paymentDate,
                description: label,
                debit      : p.type.toString() == "PAID"     ? p.amount : 0.0,
                credit     : p.type.toString() == "RECEIVED" ? p.amount : 0.0,
                isOpening  : false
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
}
