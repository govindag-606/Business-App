package com.trading.app.entity

import com.trading.app.entity.ledger.Transaction
import org.junit.jupiter.api.Test
import static org.junit.jupiter.api.Assertions.assertEquals

// ponytail: single runnable check for the discount branch of calculateAmount.
// Existing 89 tests exercise the discount=0 path (null → 0 via ?: fallback);
// this locks in the pre-tax subtraction so a future edit can't silently drop it.
class TransactionDiscountTest {

    @Test
    void amountSubtractsDiscount() {
        def t = new Transaction(quantity: 10.0G, rate: 100.0G, discountAmount: 150.0G)
        t.calculateAmount()
        assertEquals(0, (850.0G).compareTo(t.amount))
    }

    @Test
    void discountLargerThanGrossClampsToZero() {
        def t = new Transaction(quantity: 1.0G, rate: 100.0G, discountAmount: 500.0G)
        t.calculateAmount()
        assertEquals(0, (0.0G).compareTo(t.amount))
    }

    @Test
    void nullDiscountBehavesAsZero() {
        def t = new Transaction(quantity: 5.0G, rate: 20.0G, discountAmount: null)
        t.calculateAmount()
        assertEquals(0, (100.0G).compareTo(t.amount))
    }
}
