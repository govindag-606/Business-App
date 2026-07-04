package com.trading.app.service

import com.trading.app.entity.ledger.Transaction
import com.trading.app.entity.ledger.TransactionType
import com.trading.app.entity.party.Party
import com.trading.app.entity.party.PartyType
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

import static org.junit.jupiter.api.Assertions.assertEquals
import static org.junit.jupiter.api.Assertions.assertNotNull
import static org.junit.jupiter.api.Assertions.assertTrue

/**
 * Pure-unit tests for BalanceCalculator.recalculatePartyBalance.
 *
 * No Spring context, no @Transactional, no @Autowired — direct instantiation
 * so the whole class compiles + runs in well under 100ms (Groovy compile is the floor).
 *
 * dueAmount is normally a @Formula (DB-computed), but the field is a plain BigDecimal
 * property on the entity — Hibernate only writes to it at load time. In unit tests
 * we set it directly. paymentHistory is set to [] so updatePaymentState() sums cleanly.
 */
class BalanceCalculatorTest {

    BalanceCalculator calc

    @BeforeEach
    void setUp() {
        calc = new BalanceCalculator()
    }

    /** Build a Transaction with the fields BalanceCalculator actually reads. */
    private static Transaction tx(TransactionType type, BigDecimal due, BigDecimal amount = null) {
        return new Transaction(
                type: type,
                amount: (amount ?: due),   // updatePaymentState recomputes due = amount - paid
                dueAmount: due,
                paidAmount: 0.0G,
                paymentHistory: []          // must be non-null; sum{} on [] yields null, coalesced to 0
        )
    }

    @Test
    void supplierWithTwoPurchases_balanceIsNegativeSumOfDues() {
        Party supplier = new Party(type: PartyType.SUPPLIER, currentBalance: 0.0G)
        List<Transaction> txns = [
                tx(TransactionType.PURCHASE, 100.0G),
                tx(TransactionType.PURCHASE, 200.0G)
        ]

        calc.recalculatePartyBalance(supplier, txns)

        assertEquals(0, (-300.0G).compareTo(supplier.currentBalance),
                "SUPPLIER balance should be -sum(purchaseDue) (we owe them 300)")
        assertNotNull(supplier.lastUpdated, "lastUpdated must be stamped")
    }

    @Test
    void buyerWithTwoSales_balanceIsPositiveSumOfDues() {
        Party buyer = new Party(type: PartyType.BUYER, currentBalance: 0.0G)
        List<Transaction> txns = [
                tx(TransactionType.SALE, 50.0G),
                tx(TransactionType.SALE, 75.0G)
        ]

        calc.recalculatePartyBalance(buyer, txns)

        assertEquals(0, 125.0G.compareTo(buyer.currentBalance),
                "BUYER balance should be +sum(saleDue) (they owe us 125)")
    }

    @Test
    void bothWithOneSaleAndOnePurchase_balanceIsSaleDueMinusPurchaseDue() {
        Party both = new Party(type: PartyType.BOTH, currentBalance: 0.0G)
        List<Transaction> txns = [
                tx(TransactionType.SALE, 200.0G),
                tx(TransactionType.PURCHASE, 50.0G)
        ]

        calc.recalculatePartyBalance(both, txns)

        assertEquals(0, 150.0G.compareTo(both.currentBalance),
                "BOTH balance should be saleDue - purchaseDue = 200 - 50 = 150")
    }

    @Test
    void emptyTransactionList_balanceIsZero() {
        Party p = new Party(type: PartyType.BUYER, currentBalance: 999.0G)

        calc.recalculatePartyBalance(p, [])

        assertEquals(0, 0.0G.compareTo(p.currentBalance),
                "Empty transactions must reset currentBalance to 0")
    }

    @Test
    void updatePaymentStateIsCalled_stalDueAmountIsRecomputedFromPaymentHistory() {
        // Seed a transaction with a stale dueAmount that doesn't match amount - paid.
        // If recalculatePartyBalance calls updatePaymentState(), the stale 999 will be
        // overwritten with (amount 100 - paid 0) = 100, and the party's balance will
        // reflect the recomputed 100 — NOT the stale 999.
        Transaction stale = new Transaction(
                type: TransactionType.SALE,
                amount: 100.0G,
                paidAmount: 0.0G,
                dueAmount: 999.0G,          // deliberately wrong; must be overwritten
                paymentHistory: []
        )
        Party buyer = new Party(type: PartyType.BUYER, currentBalance: 0.0G)

        calc.recalculatePartyBalance(buyer, [stale])

        assertEquals(0, 100.0G.compareTo(stale.dueAmount),
                "updatePaymentState() must have been called — dueAmount recomputed to amount - paid")
        assertEquals(0, 100.0G.compareTo(buyer.currentBalance),
                "Balance must use the recomputed dueAmount (100), not the stale seed (999)")
        assertTrue(stale.dueAmount < 999.0G, "stale dueAmount must have been replaced")
    }
}
