package com.trading.app.entity

import com.trading.app.entity.ledger.Transaction
import com.trading.app.entity.ledger.TransactionType
import com.trading.app.entity.party.Party
import com.trading.app.entity.party.PartyType
import org.junit.jupiter.api.Test
import static org.junit.jupiter.api.Assertions.assertFalse
import static org.junit.jupiter.api.Assertions.assertTrue

/**
 * Verify centralized invoice eligibility logic (commit dcae927).
 * Rule: Regular tax invoices only for SALE transactions that are NOT (B2B && >= 50k).
 * Button and endpoint use Transaction.isRegularInvoiceViewable() — single source of truth.
 */
class TransactionInvoiceEligibilityTest {

    // ===== POSITIVE CASES: Invoice SHOULD be viewable =====

    @Test
    void regularInvoiceViewableForB2CSale10k() {
        def party = new Party(name: "Retail Store", type: PartyType.BOTH)  // B2C: no GSTIN
        def t = new Transaction(
            party: party,
            type: TransactionType.SALE,
            quantity: 100.0G,
            rate: 100.0G,  // 10,000 total
            discountAmount: 0.0G
        )
        t.calculateAmount()
        assertTrue(t.isRegularInvoiceViewable(), "B2C SALE ₹10k should show invoice button")
    }

    @Test
    void regularInvoiceViewableForB2SaleLarge() {
        def party = new Party(name: "Retail Store", type: PartyType.BOTH)  // B2C
        def t = new Transaction(
            party: party,
            type: TransactionType.SALE,
            quantity: 10000.0G,
            rate: 500.0G,  // 5,000,000 total
            discountAmount: 0.0G
        )
        t.calculateAmount()
        assertTrue(t.isRegularInvoiceViewable(), "B2C SALE any amount should show invoice button")
    }

    @Test
    void regularInvoiceViewableForB2BSmallSale25k() {
        def party = new Party(
            name: "ABC Corp",
            type: PartyType.BOTH,
            gstNumber: "27AAPCT0139D1Z5"  // GST-registered: B2B
        )
        def t = new Transaction(
            party: party,
            type: TransactionType.SALE,
            quantity: 250.0G,
            rate: 100.0G,  // 25,000 total
            discountAmount: 0.0G
        )
        t.calculateAmount()
        assertTrue(t.isRegularInvoiceViewable(), "B2B SALE ₹25k should show invoice button")
    }

    @Test
    void regularInvoiceViewableForB2BSmallSale49_999() {
        def party = new Party(
            name: "ABC Corp",
            type: PartyType.BOTH,
            gstNumber: "27AAPCT0139D1Z5"  // B2B
        )
        def t = new Transaction(
            party: party,
            type: TransactionType.SALE,
            quantity: 499.99G,
            rate: 100.0G,  // 49,999 total
            discountAmount: 0.0G
        )
        t.calculateAmount()
        assertTrue(t.isRegularInvoiceViewable(), "B2B SALE ₹49,999 (just under 50k) should show invoice button")
    }

    // ===== EDGE CASE: Exactly at 50k boundary =====

    @Test
    void regularInvoiceNOTViewableForB2BExactly50k() {
        def party = new Party(
            name: "ABC Corp",
            type: PartyType.BOTH,
            gstNumber: "27AAPCT0139D1Z5"  // B2B
        )
        def t = new Transaction(
            party: party,
            type: TransactionType.SALE,
            quantity: 500.0G,
            rate: 100.0G,  // 50,000 exactly
            discountAmount: 0.0G
        )
        t.calculateAmount()
        assertFalse(t.isRegularInvoiceViewable(), "B2B SALE ₹50k requires e-Invoice, regular NOT available")
    }

    // ===== NEGATIVE CASES: Invoice should NOT be viewable =====

    @Test
    void regularInvoiceNOTViewableForB2BAbove50k() {
        def party = new Party(
            name: "ABC Corp",
            type: PartyType.BOTH,
            gstNumber: "27AAPCT0139D1Z5"  // B2B
        )
        def t = new Transaction(
            party: party,
            type: TransactionType.SALE,
            quantity: 600.0G,
            rate: 100.0G,  // 60,000 total
            discountAmount: 0.0G
        )
        t.calculateAmount()
        assertFalse(t.isRegularInvoiceViewable(), "B2B SALE ₹60k requires e-Invoice, regular NOT available")
    }

    @Test
    void regularInvoiceNOTViewableForPurchaseTransaction() {
        def party = new Party(
            name: "ABC Supplier",
            type: PartyType.BOTH,
            gstNumber: "27AAPCT0139D1Z5"
        )
        def t = new Transaction(
            party: party,
            type: TransactionType.PURCHASE,  // Wrong type: PURCHASE not SALE
            quantity: 100.0G,
            rate: 100.0G,  // 10,000 total
            discountAmount: 0.0G
        )
        t.calculateAmount()
        assertFalse(t.isRegularInvoiceViewable(), "PURCHASE transactions (vendor invoices) should NOT show regular invoice button")
    }

    @Test
    void regularInvoiceNOTViewableForB2CPurchase() {
        def party = new Party(name: "Retail Store", type: PartyType.BOTH)  // B2C
        def t = new Transaction(
            party: party,
            type: TransactionType.PURCHASE,  // PURCHASE type
            quantity: 100.0G,
            rate: 100.0G,
            discountAmount: 0.0G
        )
        t.calculateAmount()
        assertFalse(t.isRegularInvoiceViewable(), "Even B2C PURCHASE should NOT show invoice (only SALE eligible)")
    }

    // ===== SPECIAL CASES =====

    @Test
    void regularInvoiceNOTViewableWhenNullAmount() {
        def party = new Party(name: "ABC Corp", type: PartyType.BOTH, gstNumber: "27AAPCT0139D1Z5")
        def t = new Transaction(
            party: party,
            type: TransactionType.SALE,
            amount: null  // Explicitly null
        )
        // null amount: isEInvoiceEligible() returns (amount ?: 0.0G) >= 50k → 0 >= 50k → false
        // So isRegularInvoiceViewable() should return true (SALE && !false = true)
        assertTrue(t.isRegularInvoiceViewable(), "B2B SALE with null amount (defaults to 0) should show invoice")
    }

    @Test
    void regularInvoiceViewableAfterDiscount() {
        // Example: gross 60k, discount 15k → amount = 45k → NOT e-invoice eligible → regular invoice viewable
        def party = new Party(
            name: "ABC Corp",
            type: PartyType.BOTH,
            gstNumber: "27AAPCT0139D1Z5"
        )
        def t = new Transaction(
            party: party,
            type: TransactionType.SALE,
            quantity: 600.0G,
            rate: 100.0G,  // 60,000 gross
            discountAmount: 15000.0G  // discount → 45,000 net
        )
        t.calculateAmount()  // computes: 60k - 15k = 45k
        assertTrue(t.isRegularInvoiceViewable(), "B2B SALE ₹45k net (after discount) should show invoice")
    }

    // ===== VERIFY CONSISTENCY BETWEEN isEInvoiceEligible and isRegularInvoiceViewable =====

    @Test
    void eInvoiceEligibleImpliesNotRegularInvoiceViewable() {
        def party = new Party(name: "ABC Corp", type: PartyType.BOTH, gstNumber: "27AAPCT0139D1Z5")
        def t = new Transaction(
            party: party,
            type: TransactionType.SALE,
            quantity: 500.0G,
            rate: 100.0G,  // 50,000
            discountAmount: 0.0G
        )
        t.calculateAmount()
        assertTrue(t.isEInvoiceEligible(), "Verify: ₹50k B2B SALE is e-invoice eligible")
        assertFalse(t.isRegularInvoiceViewable(), "Verify: isRegularInvoiceViewable = type == SALE && !isEInvoiceEligible")
    }

    @Test
    void regularInvoiceViewableForNonEInvoiceEligibleSale() {
        def party = new Party(name: "ABC Corp", type: PartyType.BOTH, gstNumber: "27AAPCT0139D1Z5")
        def t = new Transaction(
            party: party,
            type: TransactionType.SALE,
            quantity: 250.0G,
            rate: 100.0G,  // 25,000
            discountAmount: 0.0G
        )
        t.calculateAmount()
        assertFalse(t.isEInvoiceEligible(), "Verify: ₹25k B2B SALE is NOT e-invoice eligible")
        assertTrue(t.isRegularInvoiceViewable(), "Verify: isRegularInvoiceViewable = type == SALE && !false = true")
    }
}
