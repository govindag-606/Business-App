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
    void isRegularInvoiceViewableB2B_FirmUnder5Cr() {
        def party = new Party(name: "ABC Corp", type: PartyType.BOTH, gstNumber: "27AAPCT0139D1Z5")
        def t = new Transaction(party: party, type: TransactionType.SALE, quantity: 500.0G, rate: 100.0G)
        t.calculateAmount()
        // Firm turnover ₹2 crore (< ₹5 crore) → regular invoice allowed
        assertTrue(t.isRegularInvoiceViewable(new BigDecimal("20000000")))
    }

    @Test
    void isRegularInvoiceViewableB2B_FirmOver5Cr() {
        def party = new Party(name: "ABC Corp", type: PartyType.BOTH, gstNumber: "27AAPCT0139D1Z5")
        def t = new Transaction(party: party, type: TransactionType.SALE, quantity: 500.0G, rate: 100.0G)
        t.calculateAmount()
        // Firm turnover ₹10 crore (> ₹5 crore) → regular invoice NOT allowed
        assertFalse(t.isRegularInvoiceViewable(new BigDecimal("100000000")))
    }

    @Test
    void isRegularInvoiceViewableB2C_AlwaysAllowed() {
        def party = new Party(name: "Retail Store", type: PartyType.BOTH)  // B2C: no GSTIN
        def t = new Transaction(party: party, type: TransactionType.SALE, quantity: 500.0G, rate: 100.0G)
        t.calculateAmount()
        // B2C is always allowed regardless of firm turnover
        assertTrue(t.isRegularInvoiceViewable(new BigDecimal("100000000")))
    }

    @Test
    void isRegularInvoiceViewableNotSaleType() {
        def party = new Party(name: "ABC Corp", type: PartyType.BOTH, gstNumber: "27AAPCT0139D1Z5")
        def t = new Transaction(party: party, type: TransactionType.PURCHASE, amount: 50000.0G)
        // PURCHASE type → regular invoice never allowed
        assertFalse(t.isRegularInvoiceViewable(new BigDecimal("20000000")))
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
