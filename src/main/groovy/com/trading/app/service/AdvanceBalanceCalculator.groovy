package com.trading.app.service

import com.trading.app.entity.ledger.CashPayment
import com.trading.app.entity.ledger.PaymentMode
import com.trading.app.entity.ledger.PaymentType
import com.trading.app.entity.ledger.Transaction
import com.trading.app.entity.ledger.TransactionType
import com.trading.app.exception.ValidationException
import com.trading.app.entity.party.Party
import org.springframework.stereotype.Component

/**
 * Operates on two non-negative fields on Party: advanceReceived (party paid us)
 * and advanceGiven (we paid party). Each method names exactly one operation —
 * no sign conventions, no inverted flags.
 *
 * USABILITY RULES
 *   SALE     transactions consume advanceReceived (we deliver goods against their advance to us)
 *   PURCHASE transactions consume advanceGiven    (they deliver goods against our advance to them)
 */
@Component
class AdvanceBalanceCalculator {

    // ============================================================
    // RECORDING new cash advances (called from CashPaymentService)
    // ============================================================

    /**
     * Party paid us cash in advance. We now owe them goods (or a refund).
     *
     * <p>NOTE: This is a primitive. The "at most one of advanceReceived/advanceGiven is
     * non-zero" invariant is enforced by callers (CashPaymentService) that call
     * {@link #settleGiven} on the opposite side first and then pass only the FRESH remainder
     * to this method. A new caller must do the same, or {@link #refreshFromEvents} will heal
     * the drift on the next delete.
     */
    void recordReceived(Party party, BigDecimal amount) {
        if (!amount || amount <= 0) return
        party.advanceReceived = (party.advanceReceived ?: 0.0G) + amount
        party.lastUpdated = new Date()
    }

    /**
     * We paid party cash in advance. They now owe us goods.
     *
     * <p>Primitive — settle the opposite side ({@link #refundReceived}) first for FRESH
     * remainder only. See {@link #recordReceived} for the full invariant note.
     */
    void recordGiven(Party party, BigDecimal amount) {
        if (!amount || amount <= 0) return
        party.advanceGiven = (party.advanceGiven ?: 0.0G) + amount
        party.lastUpdated = new Date()
    }

    // ============================================================
    // CONSUMING advances during transactions (from AdvanceService)
    // ============================================================

    /** Consume advance to settle (part of) a transaction.
     *   SALE      → advanceReceived -= amount  (we deliver against their advance to us)
     *   PURCHASE  → advanceGiven    -= amount  (they deliver against our advance to them)
     */
    void consumeForTransaction(Party party, String transactionType, BigDecimal amount) {
        if (!amount || amount <= 0) return
        if (transactionType == "SALE") {
            BigDecimal current = party.advanceReceived ?: 0.0G
            if (amount > current) throw new ValidationException(
                "Advance amount (₹${amount}) exceeds ${party.name}'s available advance received of ₹${current}.")
            party.advanceReceived = current - amount
        } else if (transactionType == "PURCHASE") {
            BigDecimal current = party.advanceGiven ?: 0.0G
            if (amount > current) throw new ValidationException(
                "Advance amount (₹${amount}) exceeds ${party.name}'s available advance given of ₹${current}.")
            party.advanceGiven = current - amount
        }
        party.lastUpdated = new Date()
    }

    /** Reverse a previous consumeForTransaction (e.g. edit/delete of transaction). */
    void reverseConsumption(Party party, String transactionType, BigDecimal amount) {
        if (!amount || amount <= 0) return
        if (transactionType == "SALE") {
            party.advanceReceived = (party.advanceReceived ?: 0.0G) + amount
        } else if (transactionType == "PURCHASE") {
            party.advanceGiven = (party.advanceGiven ?: 0.0G) + amount
        }
        party.lastUpdated = new Date()
    }

    /** Party paid back (part of) what they owed us (advanceGiven: opening receivable or our advance). */
    void settleGiven(Party party, BigDecimal amount) {
        if (!amount || amount <= 0) return
        BigDecimal current = party.advanceGiven ?: 0.0G
        if (amount > current) throw new ValidationException(
            "Settlement amount (₹${amount}) exceeds what ${party.name} owes (₹${current}).")
        party.advanceGiven = current - amount
        party.lastUpdated = new Date()
    }

    /** Refund part of received-advance (cash flowing back to party). */
    void refundReceived(Party party, BigDecimal amount) {
        if (!amount || amount <= 0) return
        BigDecimal current = party.advanceReceived ?: 0.0G
        if (amount > current) throw new ValidationException(
            "Refund amount (₹${amount}) exceeds ${party.name}'s advance received of ₹${current}.")
        party.advanceReceived = current - amount
        party.lastUpdated = new Date()
    }

    /**
     * A party is ahead on one side only. When undoing an entry leaves both sides filled, or one below zero,
     * the two cancel out.
     * @return amount taken off both sides (negative: the received side was overdrawn and was filled up)
     */
    BigDecimal netOff(Party party) {
        BigDecimal received = party.advanceReceived ?: 0.0G
        BigDecimal net = received - (party.advanceGiven ?: 0.0G)
        party.advanceReceived = net.max(0.0G)
        party.advanceGiven    = net.negate().max(0.0G)
        party.lastUpdated = new Date()
        return received - party.advanceReceived
    }

    // ============================================================
    // QUERIES
    // ============================================================

    /** Amount of advance usable to settle a transaction of the given type. */
    BigDecimal calculateUsableAdvance(Party party, String transactionType, BigDecimal existingAdvance = 0.0G) {
        if (transactionType == "SALE")     return party.advanceReceived ?: 0.0G
        if (transactionType == "PURCHASE") return party.advanceGiven    ?: 0.0G
        return 0.0G
    }

    Map calculateAvailableAdvance(Party party, String transactionType,
                                  BigDecimal dueAmount, BigDecimal existingAdvance = 0.0G) {
        BigDecimal usable = calculateUsableAdvance(party, transactionType)
        BigDecimal totalUsable = usable + (existingAdvance ?: 0.0G)
        BigDecimal maxAllowed = [totalUsable, dueAmount ?: 0.0G].min()
        maxAllowed = Math.max(0.0G, maxAllowed)  // Guard against negative if due < 0 (shouldn't happen, but safe)
        return [availableAdvance: totalUsable, maxAdvance: maxAllowed]
    }

    /**
     * NEW-J follow-up (owner-approved 2026-12-30): recompute advanceReceived / advanceGiven
     * from the party's cash payments + transactions so the cached columns stay honest after a
     * mid-history delete/edit. Pure derivation — ignores the current values.
     *
     * Invariant across every settle-first mutation in this class: at most one of
     * (advanceReceived, advanceGiven) is non-zero at any time. So the full state collapses
     * to one signed net:
     *   net = Σ RECEIVED - Σ PAID - Σ SALE advance applied + Σ PURCHASE advance applied
     *   advanceReceived = max(0, net)     advanceGiven = max(0, -net)
     */
    void refreshFromEvents(Party party, List<CashPayment> cashPayments, List<Transaction> transactions) {
        BigDecimal net = 0.0G
        cashPayments?.each { CashPayment p ->
            if (p.amount == null) return
            if (p.type == PaymentType.RECEIVED) net += p.amount
            else if (p.type == PaymentType.PAID) net -= p.amount
        }
        transactions?.each { Transaction t ->
            def advance = t.paymentHistory?.find { it.paymentMode == PaymentMode.ADVANCE }
            if (advance?.amount == null) return
            if (t.type == TransactionType.SALE)          net -= advance.amount
            else if (t.type == TransactionType.PURCHASE) net += advance.amount
        }
        party.advanceReceived = net.signum() > 0 ?  net          : 0.0G
        party.advanceGiven    = net.signum() < 0 ? net.negate()  : 0.0G
        party.lastUpdated = new Date()
    }

    void validateAdvanceAmount(BigDecimal amount, BigDecimal usable, BigDecimal remaining, Party party = null) {
        if (!amount || amount <= 0)
            throw new ValidationException("Advance amount must be greater than 0")
        if (amount > usable) {
            String who = party ? "${party.name}'s" : "the"
            throw new ValidationException(
                "Advance amount (₹${amount}) exceeds ${who} available advance of ₹${usable}. " +
                "Reduce the advance applied, or record more advance for this party first."
            )
        }
        if (amount > remaining)
            throw new ValidationException(
                "Advance amount (₹${amount}) exceeds the unpaid balance of this transaction (₹${remaining}). " +
                "This transaction only needs ₹${remaining} more to be fully paid."
            )
        if (party && !party.isWithinMaxTransactionAmount(amount)) {
            throw new ValidationException(
                "Advance of ₹${amount} exceeds the per-party cap for '${party.name}' " +
                "(₹${party.maxTransactionAmount}). Raise the cap on the party edit page if intentional."
            )
        }
    }

}
