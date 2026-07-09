package com.trading.app.entity

import com.trading.app.entity.ledger.Transaction
import com.trading.app.entity.ledger.TransactionType
import com.trading.app.entity.party.Party
import com.trading.app.entity.party.PartyType
import org.junit.jupiter.api.Test
import static org.junit.jupiter.api.Assertions.assertFalse
import static org.junit.jupiter.api.Assertions.assertTrue

// ponytail: narrow tests for GST business rules boundary conditions
// Focus: e-Invoice, e-Way Bill, B2B detection
class TransactionGstRulesTest {

    @Test
    void isB2BDetectsRegisteredParty() {
        def party = new Party(name: "ABC Corp", type: PartyType.BOTH, gstNumber: "27AAPCT0139D1Z5")
        def t = new Transaction(party: party, quantity: 1.0G, rate: 1000.0G)
        assertTrue(t.isB2B())
    }

    @Test
    void isB2BIgnoresUnregisteredParty() {
        def party = new Party(name: "Retail Store", type: PartyType.BOTH)  // no gstNumber
        def t = new Transaction(party: party, quantity: 1.0G, rate: 1000.0G)
        assertFalse(t.isB2B())
    }

    @Test
    void isEInvoiceEligibleAtBoundary50k() {
        def party = new Party(name: "ABC Corp", type: PartyType.BOTH, gstNumber: "27AAPCT0139D1Z5")
        def t = new Transaction(party: party, quantity: 500.0G, rate: 100.0G)  // 50,000 exactly
        t.calculateAmount()
        assertTrue(t.isEInvoiceEligible())
    }

    @Test
    void isEInvoiceNotEligibleBelow50k() {
        def party = new Party(name: "ABC Corp", type: PartyType.BOTH, gstNumber: "27AAPCT0139D1Z5")
        def t = new Transaction(party: party, quantity: 499.0G, rate: 100.0G)  // 49,900
        t.calculateAmount()
        assertFalse(t.isEInvoiceEligible())
    }

    @Test
    void isEInvoiceNotEligibleForB2C() {
        def party = new Party(name: "Retail Store", type: PartyType.BOTH)  // B2C: no GSTIN
        def t = new Transaction(party: party, quantity: 500.0G, rate: 100.0G)  // 50,000
        t.calculateAmount()
        assertFalse(t.isEInvoiceEligible())
    }

    @Test
    void isEInvoiceHandlesNullAmount() {
        def party = new Party(name: "ABC Corp", type: PartyType.BOTH, gstNumber: "27AAPCT0139D1Z5")
        def t = new Transaction(party: party, amount: null)
        assertFalse(t.isEInvoiceEligible())  // amount ?: 0.0G defaults to 0, which is < 50k
    }

    @Test
    void isEWayBillEligibleAtBoundary50kInterState() {
        def t = new Transaction(quantity: 500.0G, rate: 100.0G)
        t.calculateAmount()
        assertTrue(t.isEWayBillEligible("09", "22"))  // Intra-state diff = inter-state
    }

    @Test
    void isEWayBillNotEligibleBelow50k() {
        def t = new Transaction(quantity: 499.0G, rate: 100.0G)
        t.calculateAmount()
        assertFalse(t.isEWayBillEligible("09", "22"))
    }

    @Test
    void isEWayBillNotEligibleSameState() {
        def t = new Transaction(quantity: 500.0G, rate: 100.0G)
        t.calculateAmount()
        assertFalse(t.isEWayBillEligible("09", "09"))  // Same state
    }

    @Test
    void isEWayBillNotEligibleNullFirmState() {
        def t = new Transaction(quantity: 500.0G, rate: 100.0G)
        t.calculateAmount()
        assertFalse(t.isEWayBillEligible(null, "22"))  // Missing firm state code
    }

    @Test
    void isEWayBillNotEligibleNullBuyerState() {
        def t = new Transaction(quantity: 500.0G, rate: 100.0G)
        t.calculateAmount()
        assertFalse(t.isEWayBillEligible("09", null))  // Missing buyer state code
    }

    @Test
    void isEWayBillNotEligibleEmptyFirmState() {
        def t = new Transaction(quantity: 500.0G, rate: 100.0G)
        t.calculateAmount()
        assertFalse(t.isEWayBillEligible("", "22"))
    }

    @Test
    void isEWayBillNotEligibleWhitespaceState() {
        def t = new Transaction(quantity: 500.0G, rate: 100.0G)
        t.calculateAmount()
        assertFalse(t.isEWayBillEligible("  ", "22"))
    }
}
