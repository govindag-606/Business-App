package com.trading.app.service
import groovy.transform.PackageScope
import com.trading.app.exception.AdvanceBalanceException

import com.trading.app.exception.ValidationException
import com.trading.app.entity.*
import com.trading.app.entity.account.*
import com.trading.app.entity.party.*
import com.trading.app.entity.ledger.*
import com.trading.app.repository.PartyRepository
import com.trading.app.service.AdvanceBalanceCalculator
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional

/**
 * Encapsulates the advance-ledger side of transactions:
 *  - applying an advance to a transaction (consume usable advance, record a PaymentHistory entry)
 *  - reversing an advance previously applied to a transaction (restore the party's advance balance)
 *
 * @Transactional(MANDATORY) enforces that callers (TransactionService / PaymentService)
 * already opened a transaction — fails fast instead of silently auto-committing.
 */
@Service
class AdvanceService {

    @PackageScope final AdvanceBalanceCalculator advanceBalanceCalculator
    @PackageScope final PartyRepository partyRepository
    @PackageScope final PaymentService paymentService

    AdvanceService(AdvanceBalanceCalculator advanceBalanceCalculator, PartyRepository partyRepository, PaymentService paymentService) {
        this.advanceBalanceCalculator = advanceBalanceCalculator
        this.partyRepository = partyRepository
        this.paymentService = paymentService
    }

    /**
     * Apply an advance amount to a transaction. Validates against the party's usable
     * advance and the transaction's remaining balance, debits the advance balance and
     * records the application as a PaymentHistory entry.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    void applyAdvanceToTransaction(Transaction transaction, BigDecimal advanceAmount) {
        def party = transaction.party

        BigDecimal usableAdvance = advanceBalanceCalculator.calculateUsableAdvance(party, transaction.type.toString())
        BigDecimal alreadyPaid = transaction.realCashPaid()
        BigDecimal remaining = transaction.amount - alreadyPaid

        if (advanceAmount > usableAdvance) {
            throw new ValidationException(
                "Advance amount (₹${advanceAmount}) exceeds ${party.name}'s available advance of ₹${usableAdvance}. " +
                "Reduce the advance applied, or record more advance for this party first."
            )
        }
        if (advanceAmount > remaining) {
            throw new ValidationException(
                "Advance amount (₹${advanceAmount}) exceeds the unpaid balance of this transaction (₹${remaining}). " +
                "This transaction only needs ₹${remaining} more to be fully paid."
            )
        }

        advanceBalanceCalculator.consumeForTransaction(party, transaction.type.name(), advanceAmount)
        partyRepository.save(party)

        paymentService.addPaymentRecord(transaction, advanceAmount, transaction.transactionDate.toLocalDate(), "ADVANCE", null, "Paid from advance balance")
    }

    /**
     * Reverse an advance that was previously applied. Restores the party's advance
     * balance and persists the change. Caller is responsible for removing the
     * corresponding PaymentHistory entry (where applicable).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    void reverseAdvanceOnTransaction(Party party, TransactionType type, BigDecimal amount) {
        advanceBalanceCalculator.reverseConsumption(party, type.name(), amount)
        partyRepository.save(party)
    }
}
