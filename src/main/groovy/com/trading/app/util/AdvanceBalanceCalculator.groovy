package com.trading.app.util

import com.trading.app.entity.Party
import org.springframework.stereotype.Component

@Component
class AdvanceBalanceCalculator {

    /**
     * ADVANCE BALANCE SEMANTICS — THE CORE CONVENTION
     * ─────────────────────────────────────────────────
     *
     * party.advanceBalance uses a SINGLE sign convention to represent all advance/prepaid positions:
     *
     *   POSITIVE (+) = Party owes us (we have goods/cash/credit to give them)
     *     • Buyer paid us advance → we deliver goods/services
     *     • Supplier owes us (opening balance) → we deliver goods to them
     *     • Net effect: party has credit with us
     *
     *   NEGATIVE (-) = We owe party (they have goods/cash/credit we use)
     *     • Supplier gave us advance → we consume goods from them
     *     • Buyer owes us (opening balance) → we owe goods to them
     *     • Net effect: we have credit with party
     *
     *   ZERO = No advance/prepaid position between us
     *
     *
     * APPLICATION IN TRANSACTION TYPES
     * ──────────────────────────────────
     *
     * For SALE transactions (we sell goods to party):
     *   • Positive balance → party paid advance, we deliver from it
     *   • Negative balance → party gave us advance (opposite direction, can't use)
     *   • Usable = max(advanceBalance, 0)
     *
     * For PURCHASE transactions (we buy goods from party):
     *   • Negative balance → we gave supplier advance, they deliver from it
     *   • Positive balance → supplier gave us advance (opposite direction, can't use)
     *   • Usable = abs(min(advanceBalance, 0)) = max(-advanceBalance, 0)
     *
     *
     * OPENING BALANCE ENCODING
     * ──────────────────────────
     *
     * Opening balances (from before app) are stored as CashPayment with paymentMode="OPENING".
     * The paymentMode field is a display tag; the PaymentType determines the sign:
     *
     *   PaymentType.RECEIVED (opening balance was positive):
     *     → Party paid us (opening receivable)
     *     → Stored as advance with transactionType="PURCHASE" → advanceBalance += amount
     *     → Net: advanceBalance positive (they owe us)
     *
     *   PaymentType.PAID (opening balance was negative):
     *     → We paid party (opening payable)
     *     → Stored as advance with transactionType="SALE" → advanceBalance -= amount
     *     → Net: advanceBalance negative (we owe them)
     *
     * This ensures opening balances are correctly encoded in the same sign convention.
     *
     *
     * PAYMENT-TO-TRANSACTION TYPE MAPPING (for CashPayment)
     * ───────────────────────────────────────────────────────
     *
     *   PaymentType.RECEIVED + transactionType="PURCHASE":
     *     Example: "We received ₹1000 from supplier as opening balance"
     *     → adjustAdvanceBalance(party, "PURCHASE", 1000, false)
     *     → advanceBalance += 1000 (supplier owes us goods)
     *
     *   PaymentType.PAID + transactionType="SALE":
     *     Example: "We paid ₹500 to buyer as opening balance"
     *     → adjustAdvanceBalance(party, "SALE", 500, false)
     *     → advanceBalance -= 500 (we owe buyer goods)
     *
     *
     * METHOD PARAMETERS EXPLAINED
     * ─────────────────────────────
     *
     *   isUsage=true:
     *     • Advance is being consumed within a transaction
     *     • If isReversal=false: decrease available advance (we're using it)
     *     • If isReversal=true: increase available advance (we're un-using it)
     *
     *   isUsage=false:
     *     • Direct cash advance entry (CashPayment)
     *     • Updates party's advance balance to reflect new cash movement
     *     • Logic is inverted from isUsage=true (opposite sign effect)
     */

    /**
     * Calculate how much advance a party can use for a given transaction type.
     * Only returns positive values for usable amounts; 0 if advance is in wrong direction.
     *
     * @param party The party entity
     * @param transactionType "SALE" or "PURCHASE"
     * @param existingAdvance Advance already applied (not included in party.advanceBalance)
     * @return Usable advance amount (0 if none available or in wrong direction)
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
     * Adjust party's advance balance for a transaction.
     *
     * isUsage=true: Advance is being used/reversed in a transaction context
     *   • Forward (isReversal=false): reduce available advance
     *   • Reverse (isReversal=true): restore the advance
     *
     * isUsage=false: Direct cash advance payment (CashPayment) that affects balance
     *   • Apply the advance to party's balance (opposite sign logic)
     *   • Used for opening balances and live cash advance entries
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
            // Direct cash advance payment (CashPayment)
            if (transactionType == "SALE")     party.advanceBalance -= amount
            if (transactionType == "PURCHASE") party.advanceBalance += amount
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
            String who = party ? "${party.name}'s" : "the"
            throw new RuntimeException(
                "Advance amount (₹${amount}) exceeds ${who} available advance of ₹${usable}. " +
                "Reduce the advance applied, or record more advance for this party first."
            )
        }
        if (amount > remaining) {
            throw new RuntimeException(
                "Advance amount (₹${amount}) exceeds the unpaid balance of this transaction (₹${remaining}). " +
                "This transaction only needs ₹${remaining} more to be fully paid."
            )
        }

        if (party && party.advanceLimit > 0) {
            BigDecimal currentAdvance = (party.advanceBalance > 0) ? party.advanceBalance : 0.0
            if ((currentAdvance + amount) > party.advanceLimit) {
                throw new RuntimeException(
                    "Advance limit exceeded for ${party.name}: current advance ₹${currentAdvance} + requested ₹${amount} " +
                    "would exceed the limit of ₹${party.advanceLimit}."
                )
            }
        }
    }

}
