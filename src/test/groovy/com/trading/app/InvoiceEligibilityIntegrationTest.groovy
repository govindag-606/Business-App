package com.trading.app

import com.trading.app.entity.ledger.Transaction
import com.trading.app.entity.ledger.TransactionType
import com.trading.app.entity.party.Party
import com.trading.app.entity.party.PartyType
import org.junit.jupiter.api.Test
import static org.junit.jupiter.api.Assertions.assertFalse
import static org.junit.jupiter.api.Assertions.assertTrue

/**
 * Integration test: Verify invoice eligibility from a regular sales user's perspective.
 * Rule: Regular invoices only for SALE transactions where:
 * - B2C: Always allowed (for billing purposes)
 * - B2B: Not allowed (requires e-Invoice system)
 */
class InvoiceEligibilityIntegrationTest {

    // Test Scenario 1: B2C transaction ₹55k → should show button ✓
    // (B2C always allowed for billing)
    @Test
    void scenario1_B2C_55k_shouldShowButton() {
        def party = new Party(
            id: 1L,
            name: "Retail Customer",
            type: PartyType.BUYER
            // No gstNumber = B2C
        )

        def transaction = new Transaction(
            id: 1L,
            party: party,
            type: TransactionType.SALE,
            quantity: 550.0G,
            rate: 100.0G,  // 550 * 100 = ₹55,000
            discountAmount: 0.0G
        )
        transaction.calculateAmount()

        // B2C SALE always allowed
        assertTrue(transaction.isRegularInvoiceViewable(), "B2C SALE ₹55k: Invoice button SHOULD appear")

        println("✓ Scenario 1 PASS: B2C ₹55,000 shows button")
    }

    // Test Scenario 2: B2B transaction ₹55k → should NOT show button ✗
    // (All B2B require e-Invoice)
    @Test
    void scenario2_B2B_55k_shouldNOTShowButton() {
        def party = new Party(
            id: 2L,
            name: "Corporate Buyer",
            type: PartyType.BUYER,
            gstNumber: "27AAPCT0139D1Z5"  // GST-registered = B2B
        )

        def transaction = new Transaction(
            id: 2L,
            party: party,
            type: TransactionType.SALE,
            quantity: 550.0G,
            rate: 100.0G,  // 550 * 100 = ₹55,000
            discountAmount: 0.0G
        )
        transaction.calculateAmount()

        // B2B SALE never allowed (requires e-Invoice system)
        assertFalse(transaction.isRegularInvoiceViewable(), "B2B SALE ₹55k: Invoice button SHOULD NOT appear")

        println("✓ Scenario 2 PASS: B2B ₹55,000 button hidden (requires e-Invoice)")
    }

    // Test Scenario 3: B2B transaction ₹10k → should NOT show button ✗
    // (All B2B require e-Invoice, regardless of amount)
    @Test
    void scenario3_B2B_10k_shouldNOTShowButton() {
        def party = new Party(
            id: 3L,
            name: "Corporate Buyer",
            type: PartyType.BUYER,
            gstNumber: "27AAPCT0139D1Z5"  // B2B
        )

        def transaction = new Transaction(
            id: 3L,
            party: party,
            type: TransactionType.SALE,
            quantity: 100.0G,
            rate: 100.0G,  // 100 * 100 = ₹10,000
            discountAmount: 0.0G
        )
        transaction.calculateAmount()

        // B2B SALE never allowed (requires e-Invoice system)
        assertFalse(transaction.isRegularInvoiceViewable(), "B2B SALE ₹10k: Invoice button SHOULD NOT appear")

        println("✓ Scenario 3 PASS: B2B ₹10,000 button hidden (requires e-Invoice)")
    }

    // Test Scenario 4: B2C transaction ₹1M → should show button ✓
    // (B2C always allowed, any amount)
    @Test
    void scenario4_B2C_1M_shouldShowButton() {
        def party = new Party(
            id: 4L,
            name: "Retail Customer",
            type: PartyType.BUYER
            // No GSTIN = B2C
        )

        def transaction = new Transaction(
            id: 4L,
            party: party,
            type: TransactionType.SALE,
            quantity: 10000.0G,
            rate: 100.0G,  // 10000 * 100 = ₹1,000,000
            discountAmount: 0.0G
        )
        transaction.calculateAmount()

        // B2C SALE always allowed
        assertTrue(transaction.isRegularInvoiceViewable(), "B2C SALE ₹1M: Invoice button SHOULD appear")

        println("✓ Scenario 4 PASS: B2C ₹1,000,000 shows button")
    }

    // ===== ADDITIONAL EDGE CASES =====

    @Test
    void edgeCase_PURCHASE_shouldNOTShowButton() {
        def party = new Party(
            id: 6L,
            name: "Supplier",
            type: PartyType.SUPPLIER,
            gstNumber: "27AAPCT0139D1Z5"
        )

        def transaction = new Transaction(
            id: 6L,
            party: party,
            type: TransactionType.PURCHASE,  // PURCHASE, not SALE
            quantity: 100.0G,
            rate: 100.0G,
            discountAmount: 0.0G
        )
        transaction.calculateAmount()

        // PURCHASE type → regular invoice never allowed
        assertFalse(transaction.isRegularInvoiceViewable(), "PURCHASE: Should NOT show invoice button (only SALE eligible)")

        println("✓ Edge case PASS: PURCHASE transaction button hidden")
    }

    @Test
    void edgeCase_B2C_PURCHASE_shouldNOTShowButton() {
        def party = new Party(
            id: 7L,
            name: "Retail Supplier",
            type: PartyType.SUPPLIER
            // No GSTIN = B2C
        )

        def transaction = new Transaction(
            id: 7L,
            party: party,
            type: TransactionType.PURCHASE,  // PURCHASE, not SALE
            quantity: 100.0G,
            rate: 100.0G,
            discountAmount: 0.0G
        )
        transaction.calculateAmount()

        // B2C PURCHASE still not allowed (type is wrong, not B2C/B2B issue)
        assertFalse(transaction.isRegularInvoiceViewable(), "B2C PURCHASE: Should NOT show invoice button (only SALE eligible)")

        println("✓ Edge case PASS: B2C PURCHASE transaction button hidden")
    }

    // ===== LOGIC VERIFICATION =====

    @Test
    void verifyLogicConsistency() {
        println("\n=== Verification: Invoice Eligibility Logic (Simplified B2C/B2B) ===")
        println("Rule: isRegularInvoiceViewable() =")
        println("      type == SALE && !isB2B()")
        println("      isB2B() = party.gstNumber?.trim() ? true : false")
        println("")

        // Case 1: B2C SALE (any amount)
        def b2c55k = new Transaction(
            party: new Party(name: "B2C", type: PartyType.BUYER),  // No GSTIN
            type: TransactionType.SALE,
            quantity: 550.0G, rate: 100.0G
        )
        b2c55k.calculateAmount()
        assertTrue(b2c55k.isRegularInvoiceViewable())
        println("✓ B2C ₹55k: isRegularInvoiceViewable = true")

        // Case 2: B2B SALE (any amount)
        def b2b55k = new Transaction(
            party: new Party(name: "B2B", type: PartyType.BUYER, gstNumber: "27ABC"),
            type: TransactionType.SALE,
            quantity: 550.0G, rate: 100.0G
        )
        b2b55k.calculateAmount()
        assertFalse(b2b55k.isRegularInvoiceViewable())
        println("✓ B2B ₹55k: isRegularInvoiceViewable = false")

        // Case 3: B2C SALE with large amount
        def b2c1m = new Transaction(
            party: new Party(name: "B2C", type: PartyType.BUYER),  // No GSTIN
            type: TransactionType.SALE,
            quantity: 10000.0G, rate: 100.0G
        )
        b2c1m.calculateAmount()
        assertTrue(b2c1m.isRegularInvoiceViewable())
        println("✓ B2C ₹1M: isRegularInvoiceViewable = true")

        // Case 4: PURCHASE (any firm, any party type)
        def purchase = new Transaction(
            party: new Party(name: "Supplier", type: PartyType.SUPPLIER),
            type: TransactionType.PURCHASE,
            quantity: 100.0G, rate: 100.0G
        )
        purchase.calculateAmount()
        assertFalse(purchase.isRegularInvoiceViewable())
        println("✓ PURCHASE: isRegularInvoiceViewable = false")

        println("\n=== All core scenarios verified! (B2C/B2B Based) ===\n")
    }
}
