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
 * Tests the exact scenarios specified in commits e319466 + df9f044.
 * Rule: Regular invoices only for SALE transactions where:
 * - B2C: Always allowed (no e-Invoice requirement)
 * - B2B: Only if firm's annual turnover ≤ ₹5 crore
 */
class InvoiceEligibilityIntegrationTest {

    // Test Scenario 1: B2C transaction ₹55k → should show button ✓
    // (B2C always allowed regardless of amount)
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

        // B2C always allowed, any amount, any firm turnover
        assertTrue(transaction.isRegularInvoiceViewable(new BigDecimal("100000000")), "B2C SALE ₹55k: Invoice button SHOULD appear")

        println("✓ Scenario 1 PASS: B2C ₹55,000 shows button")
    }

    // Test Scenario 2: B2B transaction ₹55k, firm ₹2cr → should show button ✓
    // (B2B allowed when firm ≤ ₹5cr)
    @Test
    void scenario2_B2B_55k_FirmUnder5Cr_shouldShowButton() {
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

        // B2B with firm ₹2cr (< ₹5cr) → regular invoice allowed
        assertTrue(transaction.isRegularInvoiceViewable(new BigDecimal("20000000")), "B2B SALE ₹55k (firm ₹2cr): Invoice button SHOULD appear")

        println("✓ Scenario 2 PASS: B2B ₹55,000 (firm ₹2cr) shows button")
    }

    // Test Scenario 3: B2B transaction ₹10k, firm ₹10cr → should NOT show button ✗
    // (B2B NOT allowed when firm > ₹5cr)
    @Test
    void scenario3_B2B_10k_FirmOver5Cr_shouldNOTShowButton() {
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

        // B2B with firm ₹10cr (> ₹5cr) → regular invoice NOT allowed (requires e-Invoice)
        assertFalse(transaction.isRegularInvoiceViewable(new BigDecimal("100000000")), "B2B SALE ₹10k (firm ₹10cr): Invoice button SHOULD NOT appear")

        println("✓ Scenario 3 PASS: B2B ₹10,000 (firm ₹10cr > ₹5cr) button hidden")
    }

    // Test Scenario 4: B2B transaction ₹1M, firm ₹5cr exactly → should show button ✓
    // (B2B allowed when firm = ₹5cr exactly, as rule is ≤ ₹5cr)
    @Test
    void scenario4_B2B_1M_FirmAt5CrExactly_shouldShowButton() {
        def party = new Party(
            id: 4L,
            name: "Corporate Buyer",
            type: PartyType.BUYER,
            gstNumber: "27AAPCT0139D1Z5"  // B2B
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

        // B2B with firm = ₹5cr exactly (≤ ₹5cr) → regular invoice allowed
        assertTrue(transaction.isRegularInvoiceViewable(new BigDecimal("50000000")), "B2B SALE ₹1M (firm ₹5cr exactly): Invoice button SHOULD appear")

        println("✓ Scenario 4 PASS: B2B ₹1M (firm ₹5cr exactly) shows button")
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

        // PURCHASE type → regular invoice never allowed (regardless of firm turnover)
        assertFalse(transaction.isRegularInvoiceViewable(new BigDecimal("20000000")), "PURCHASE: Should NOT show invoice button (only SALE eligible)")

        println("✓ Edge case PASS: PURCHASE transaction button hidden")
    }

    // ===== LOGIC VERIFICATION =====

    @Test
    void verifyLogicConsistency() {
        println("\n=== Verification: Firm Turnover Logic (commits e319466 + df9f044) ===")
        println("Rule: isRegularInvoiceViewable(firmAnnualTurnover) =")
        println("      type == SALE && (isB2C() || (isB2B() && firmTurnover <= ₹5cr))")
        println("      isB2C() = !party.gstNumber?.trim()")
        println("")

        // Case 1: B2C SALE (any amount, any firm turnover)
        def b2c55k = new Transaction(
            party: new Party(name: "B2C", type: PartyType.BUYER),  // No GSTIN
            type: TransactionType.SALE,
            quantity: 550.0G, rate: 100.0G
        )
        b2c55k.calculateAmount()
        assertTrue(b2c55k.isRegularInvoiceViewable(new BigDecimal("100000000")))
        println("✓ B2C ₹55k (firm ₹10cr): isRegularInvoiceViewable = true")

        // Case 2: B2B SALE ₹55k, firm ₹2cr (< ₹5cr)
        def b2b55k_firm2cr = new Transaction(
            party: new Party(name: "B2B", type: PartyType.BUYER, gstNumber: "27ABC"),
            type: TransactionType.SALE,
            quantity: 550.0G, rate: 100.0G
        )
        b2b55k_firm2cr.calculateAmount()
        assertTrue(b2b55k_firm2cr.isRegularInvoiceViewable(new BigDecimal("20000000")))
        println("✓ B2B ₹55k (firm ₹2cr < ₹5cr): isRegularInvoiceViewable = true")

        // Case 3: B2B SALE ₹10k, firm ₹10cr (> ₹5cr)
        def b2b10k_firm10cr = new Transaction(
            party: new Party(name: "B2B", type: PartyType.BUYER, gstNumber: "27ABC"),
            type: TransactionType.SALE,
            quantity: 100.0G, rate: 100.0G
        )
        b2b10k_firm10cr.calculateAmount()
        assertFalse(b2b10k_firm10cr.isRegularInvoiceViewable(new BigDecimal("100000000")))
        println("✓ B2B ₹10k (firm ₹10cr > ₹5cr): isRegularInvoiceViewable = false")

        // Case 4: PURCHASE ₹10k (any firm turnover, type is wrong)
        def purchase10k = new Transaction(
            party: new Party(name: "Supplier", type: PartyType.SUPPLIER),
            type: TransactionType.PURCHASE,
            quantity: 100.0G, rate: 100.0G
        )
        purchase10k.calculateAmount()
        assertFalse(purchase10k.isRegularInvoiceViewable(new BigDecimal("20000000")))
        println("✓ PURCHASE ₹10k: isRegularInvoiceViewable = false")

        println("\n=== All 4 core scenarios verified! (Firm-Turnover Based) ===\n")
    }
}
