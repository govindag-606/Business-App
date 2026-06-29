package com.trading.app.service

import com.trading.app.entity.*
import com.trading.app.repository.PartyRepository
import com.trading.app.util.AdvanceBalanceCalculator
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Lazy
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

    private final AdvanceBalanceCalculator advanceBalanceCalculator
    private final PartyRepository partyRepository
    // TODO: Break AdvanceService ↔ PaymentService cycle by extracting shared concern to third service (e.g., AdvancePaymentService)
    private final PaymentService paymentService

    AdvanceService(AdvanceBalanceCalculator advanceBalanceCalculator, PartyRepository partyRepository, @Lazy PaymentService paymentService) {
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
            throw new RuntimeException(
                "Advance amount (₹${advanceAmount}) exceeds ${party.name}'s available advance of ₹${usableAdvance}. " +
                "Reduce the advance applied, or record more advance for this party first."
            )
        }
        if (advanceAmount > remaining) {
            throw new RuntimeException(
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
