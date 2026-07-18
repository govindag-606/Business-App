package com.trading.app.entity

import com.trading.app.entity.ledger.Transaction
import com.trading.app.entity.ledger.TransactionType
import com.trading.app.entity.party.Party
import com.trading.app.entity.party.PartyType
import org.junit.jupiter.api.Test
import static org.junit.jupiter.api.Assertions.assertFalse
import static org.junit.jupiter.api.Assertions.assertTrue

/**
 * Verify centralized invoice eligibility logic.
 * Rule: Regular tax invoices only for SALE transactions where:
 * - B2C: Always allowed (for billing purposes)
 * - B2B: Not allowed (requires e-Invoice system)
 */
class TransactionInvoiceEligibilityTest {

    // ===== POSITIVE CASES: Invoice SHOULD be viewable =====

    @Test
    void regularInvoiceViewableForB2CSale_Any_Amount() {
        def party = new Party(name: "Retail Store", type: PartyType.BOTH)  // B2C: no GSTIN
        def t = new Transaction(
            party: party,
            type: TransactionType.SALE,
            quantity: 100.0G,
            rate: 100.0G,  // 10,000 total
            discountAmount: 0.0G
        )
        t.calculateAmount()
        // B2C SALE always allowed
        assertTrue(t.isRegularInvoiceViewable(), "B2C SALE should show invoice (any amount)")
    }

    @Test
    void regularInvoiceViewableForB2C_LargeAmount() {
        def party = new Party(name: "Retail Store", type: PartyType.BOTH)  // B2C
        def t = new Transaction(
            party: party,
            type: TransactionType.SALE,
            quantity: 10000.0G,
            rate: 500.0G,  // 5,000,000 total
            discountAmount: 0.0G
        )
        t.calculateAmount()
        // B2C always allowed, even for ₹5M transaction
        assertTrue(t.isRegularInvoiceViewable(), "B2C SALE any amount should show invoice button")
    }

    @Test
    void regularInvoiceViewableForB2C_WithDiscount() {
        def party = new Party(name: "Retail Store", type: PartyType.BOTH)  // B2C
        def t = new Transaction(
            party: party,
            type: TransactionType.SALE,
            quantity: 600.0G,
            rate: 100.0G,  // 60,000 gross
            discountAmount: 15000.0G  // discount → 45,000 net
        )
        t.calculateAmount()
        // B2C SALE allowed regardless of discount
        assertTrue(t.isRegularInvoiceViewable(), "B2C SALE with discount should show invoice")
    }

    // ===== NEGATIVE CASES: Invoice should NOT be viewable =====

    @Test
    void regularInvoiceNOTViewableForB2B_Anytime() {
        def party = new Party(
            name: "ABC Corp",
            type: PartyType.BOTH,
            gstNumber: "27AAPCT0139D1Z5"  // B2B
        )
        def t = new Transaction(
            party: party,
            type: TransactionType.SALE,
            quantity: 100.0G,
            rate: 100.0G,  // Any amount
            discountAmount: 0.0G
        )
        t.calculateAmount()
        // B2B SALE never allowed (requires e-Invoice system)
        assertFalse(t.isRegularInvoiceViewable(), "B2B SALE should NOT show invoice (requires e-Invoice)")
    }

    @Test
    void regularInvoiceNOTViewableForB2B_LargeAmount() {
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
        // B2B SALE never allowed, regardless of amount
        assertFalse(t.isRegularInvoiceViewable(), "B2B SALE (any amount) NOT allowed (requires e-Invoice)")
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
            rate: 100.0G,
            discountAmount: 0.0G
        )
        t.calculateAmount()
        assertFalse(t.isRegularInvoiceViewable(), "PURCHASE transactions should NOT show regular invoice button")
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
        assertFalse(t.isRegularInvoiceViewable(), "B2C PURCHASE should NOT show invoice (only SALE eligible)")
    }
}
