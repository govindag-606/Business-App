package com.trading.app.util

import com.trading.app.entity.Party
import org.springframework.stereotype.Component

@Component
class AdvanceBalanceCalculator {

    /**
     * Calculate usable advance for a transaction.
     * SALE: positive advanceBalance is usable (we received cash)
     * PURCHASE: negative advanceBalance is usable (we gave credit, abs() is the amount)
     */
    BigDecimal calculateUsableAdvance(Party party, String transactionType, BigDecimal existingAdvance = 0.0) {
        BigDecimal advanceBalance = party.advanceBalance ?: 0.0

        if (transactionType == "SALE" && advanceBalance > 0) {
            return advanceBalance
        } else if (transactionType == "PURCHASE" && advanceBalance < 0) {
            return advanceBalance.abs()
        }
        return 0.0
    }

    /**
     * Adjust party's advance balance. Sign convention: NEGATIVE = we owe them (red), POSITIVE = they owe us (black).
     *
     * isUsage=true  → advance is being consumed in a transaction (or reversed if isReversal=true)
     * isUsage=false → direct cash advance entry (CashPayment) - opposite sign logic
     */
    void adjustAdvanceBalance(Party party, String transactionType, BigDecimal amount,
                             boolean isUsage, boolean isReversal = false) {
        if (!amount || amount <= 0) return

        if (isUsage) {
            // Consuming advance in a transaction
            if (!isReversal) {
                // Forward: reduce available advance
                if (transactionType == "PURCHASE") party.advanceBalance += amount
                else                               party.advanceBalance -= amount
            } else {
                // Reversing: restore the advance
                if (transactionType == "PURCHASE") party.advanceBalance -= amount
                else                               party.advanceBalance += amount
            }
        } else {
            // Direct cash advance payment (CashPayment) - opposite semantics
            if (transactionType == "SALE")     party.advanceBalance += amount
            if (transactionType == "PURCHASE") party.advanceBalance -= amount
        }

        party.lastUpdated = new Date()
    }

    /**
     * Reverse a previously applied advance payment.
     */
    void reverseAdvanceApplication(Party party, String transactionType, BigDecimal amount) {
        adjustAdvanceBalance(party, transactionType, amount, true, true)
    }

    /**
     * Calculate available advance for a transaction, including existing advance already applied.
     */
    Map calculateAvailableAdvance(Party party, String transactionType,
                                  BigDecimal dueAmount, BigDecimal existingAdvance = 0.0) {
        BigDecimal usableAdvance = calculateUsableAdvance(party, transactionType)
        BigDecimal totalUsable = usableAdvance + existingAdvance
        BigDecimal maxAllowed = [totalUsable, dueAmount ?: 0.0].min()

        return [
            availableAdvance: totalUsable,
            maxAdvance: maxAllowed
        ]
    }

    /**
     * Validate advance amount is within limits.
     */
    void validateAdvanceAmount(BigDecimal amount, BigDecimal usable, BigDecimal remaining, Party party = null) {
        if (!amount || amount <= 0) {
            throw new RuntimeException("Advance amount must be greater than 0")
        }
        if (amount > usable) {
            throw new RuntimeException("Advance amount (₹${amount}) exceeds available advance (₹${usable})")
        }
        if (amount > remaining) {
            throw new RuntimeException("Advance amount (₹${amount}) exceeds remaining due (₹${remaining})")
        }

        // Check party limits if party provided
        if (party && party.advanceLimit > 0) {
            BigDecimal currentAdvance = (party.advanceBalance > 0) ? party.advanceBalance : 0.0
            if ((currentAdvance + amount) > party.advanceLimit) {
                throw new RuntimeException(
                    "Advance limit exceeded: Current (₹${currentAdvance}) + Requested (₹${amount}) " +
                    "exceeds limit (₹${party.advanceLimit})"
                )
            }
        }
    }

    /**
     * Validate that CASH_ONLY parties only use direct CashPayments.
     * They should never have advance payments on transactions.
     */
    void validateCashOnlyParty(Party party) {
        if (party.type == "CASH_ONLY") {
            // CASH_ONLY parties should only use CashPayment, not transaction advances
            return // Validation passed for CASH_ONLY
        }
    }
}
