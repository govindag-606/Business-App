package com.trading.app.service

import com.trading.app.entity.party.Party
import com.trading.app.entity.party.PartyType
import com.trading.app.exception.ValidationException
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import static org.junit.jupiter.api.Assertions.*

/**
 * Fast unit tests — no Spring, no JPA. Instantiate the calculator directly and
 * drive it with in-memory Party objects.
 */
class AdvanceBalanceCalculatorTest {

    AdvanceBalanceCalculator calc

    @BeforeEach
    void setUp() {
        calc = new AdvanceBalanceCalculator()
    }

    private static Party party(BigDecimal received = 0.0G, BigDecimal given = 0.0G,
                               BigDecimal limit = 0.0G, PartyType type = PartyType.BOTH) {
        new Party(name: "P", type: type, advanceReceived: received, advanceGiven: given, maxTransactionAmount: limit)
    }

    // ─── recording ─────────────────────────────────────────────────────────

    @Test
    void recordReceived_addsToAdvanceReceived() {
        Party p = party(100.0G, 0.0G)
        calc.recordReceived(p, 50.0G)
        assertEquals(0, 150.0G.compareTo(p.advanceReceived))
        assertEquals(0, 0.0G.compareTo(p.advanceGiven))
    }

    @Test
    void recordGiven_addsToAdvanceGiven() {
        Party p = party(0.0G, 100.0G)
        calc.recordGiven(p, 25.0G)
        assertEquals(0, 125.0G.compareTo(p.advanceGiven))
    }

    @Test
    void record_zeroOrNegative_isNoOp() {
        Party p = party(100.0G, 100.0G)
        calc.recordReceived(p, 0.0G)
        calc.recordReceived(p, -50.0G)
        calc.recordGiven(p, 0.0G)
        assertEquals(0, 100.0G.compareTo(p.advanceReceived))
        assertEquals(0, 100.0G.compareTo(p.advanceGiven))
    }

    // ─── consumption ───────────────────────────────────────────────────────

    @Test
    void consumeForSale_reducesAdvanceReceived() {
        Party p = party(200.0G, 50.0G)
        calc.consumeForTransaction(p, "SALE", 75.0G)
        assertEquals(0, 125.0G.compareTo(p.advanceReceived))
        assertEquals(0, 50.0G.compareTo(p.advanceGiven), "given side untouched by SALE")
    }

    @Test
    void consumeForPurchase_reducesAdvanceGiven() {
        Party p = party(200.0G, 200.0G)
        calc.consumeForTransaction(p, "PURCHASE", 60.0G)
        assertEquals(0, 140.0G.compareTo(p.advanceGiven))
        assertEquals(0, 200.0G.compareTo(p.advanceReceived), "received side untouched by PURCHASE")
    }

    @Test
    void consumeForSale_rejectsOverdraw() {
        Party p = party(100.0G, 0.0G)
        assertThrows(ValidationException.class, { calc.consumeForTransaction(p, "SALE", 500.0G) })
        assertEquals(0, 100.0G.compareTo(p.advanceReceived), "balance untouched on overdraw")
    }

    @Test
    void consumeForPurchase_rejectsOverdraw() {
        Party p = party(0.0G, 100.0G)
        assertThrows(ValidationException.class, { calc.consumeForTransaction(p, "PURCHASE", 500.0G) })
        assertEquals(0, 100.0G.compareTo(p.advanceGiven), "balance untouched on overdraw")
    }

    @Test
    void reverseConsumption_addsBack() {
        Party p = party(50.0G, 50.0G)
        calc.reverseConsumption(p, "SALE", 30.0G)
        calc.reverseConsumption(p, "PURCHASE", 20.0G)
        assertEquals(0, 80.0G.compareTo(p.advanceReceived))
        assertEquals(0, 70.0G.compareTo(p.advanceGiven))
    }

    // ─── queries ───────────────────────────────────────────────────────────

    @Test
    void calculateUsableAdvance_saleReturnsReceived_purchaseReturnsGiven() {
        Party p = party(300.0G, 100.0G)
        assertEquals(0, 300.0G.compareTo(calc.calculateUsableAdvance(p, "SALE")))
        assertEquals(0, 100.0G.compareTo(calc.calculateUsableAdvance(p, "PURCHASE")))
        assertEquals(0, 0.0G.compareTo(calc.calculateUsableAdvance(p, "TRANSFER")), "unknown type => 0")
    }

    @Test
    void calculateAvailableAdvance_capsAtDueAmount() {
        Party p = party(1000.0G, 0.0G)
        def result = calc.calculateAvailableAdvance(p, "SALE", 300.0G)
        assertEquals(0, 1000.0G.compareTo(result.availableAdvance), "raw usable is unbounded")
        assertEquals(0, 300.0G.compareTo(result.maxAdvance), "max applied is capped by due")
    }

    // ─── validation ────────────────────────────────────────────────────────

    @Test
    void validateAdvanceAmount_rejectsZero() {
        assertThrows(ValidationException) {
            calc.validateAdvanceAmount(0.0G, 100.0G, 100.0G, party())
        }
    }

    @Test
    void validateAdvanceAmount_rejectsAboveUsable() {
        def ex = assertThrows(ValidationException) {
            calc.validateAdvanceAmount(150.0G, 100.0G, 200.0G, party())
        }
        assertTrue(ex.message.contains("exceeds"))
    }

    @Test
    void validateAdvanceAmount_rejectsAboveRemaining() {
        def ex = assertThrows(ValidationException) {
            calc.validateAdvanceAmount(150.0G, 200.0G, 100.0G, party())
        }
        assertTrue(ex.message.contains("unpaid balance"))
    }

    @Test
    void validateAdvanceAmount_rejectsExceedingMaxTransactionAmount() {
        // Per-party single-transaction cap = 100; attempt 150 → rejected
        Party p = party(0.0G, 0.0G, 100.0G)
        assertThrows(ValidationException) {
            calc.validateAdvanceAmount(150.0G, 200.0G, 200.0G, p)
        }
    }

    @Test
    void validateAdvanceAmount_passesWhenWithinAllBounds() {
        // Any thrown ValidationException fails the test. Amount 20 under cap 100.
        Party p = party(50.0G, 0.0G, 100.0G)
        calc.validateAdvanceAmount(20.0G, 200.0G, 200.0G, p)
    }

    // ─── refunds (advance repayments) ───────────────────────────────────────

    @Test
    void refundReceived_reducesAdvanceReceived() {
        Party p = party(200.0G, 0.0G)
        calc.refundReceived(p, 50.0G)
        assertEquals(0, 150.0G.compareTo(p.advanceReceived))
    }

    @Test
    void refundReceived_rejectsOverRefund() {
        Party p = party(100.0G, 0.0G)
        assertThrows(ValidationException.class, { calc.refundReceived(p, 150.0G) })
        assertEquals(0, 100.0G.compareTo(p.advanceReceived), "balance untouched on over-refund")
    }

    @Test
    void refundReceived_fullRepayment() {
        // Scenario: guddu receives 20k opening advance, then pays 20k cash to settle it
        Party p = party(20000.0G, 0.0G)  // advance received = 20k
        calc.refundReceived(p, 20000.0G)
        assertEquals(0, 0.0G.compareTo(p.advanceReceived))
        assertEquals(0, 0.0G.compareTo(p.advanceGiven))
    }
}
