package com.trading.app.entity

import com.trading.app.entity.ledger.Transaction
import com.trading.app.entity.ledger.TransactionType
import com.trading.app.entity.party.Party
import com.trading.app.entity.party.PartyType
import org.junit.jupiter.api.Test
import static org.junit.jupiter.api.Assertions.assertFalse
import static org.junit.jupiter.api.Assertions.assertTrue

/**
 * Verify centralized invoice eligibility logic (commits e319466 + df9f044).
 * Rule: Regular tax invoices only for SALE transactions where:
 * - B2C: Always allowed (no e-Invoice requirement)
 * - B2B: Only if firm's annual turnover ≤ ₹5 crore
 * Button and endpoint use Transaction.isRegularInvoiceViewable(firmAnnualTurnover) — single source of truth.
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
        // B2C always allowed regardless of amount
        assertTrue(t.isRegularInvoiceViewable(new BigDecimal("100000000")), "B2C SALE should show invoice (any amount, any firm turnover)")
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
        assertTrue(t.isRegularInvoiceViewable(new BigDecimal("100000000")), "B2C SALE any amount should show invoice button")
    }

    @Test
    void regularInvoiceViewableForB2B_FirmUnder5Cr() {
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
        // B2B with firm < ₹5cr → regular invoice allowed
        assertTrue(t.isRegularInvoiceViewable(new BigDecimal("20000000")), "B2B SALE allowed when firm ₹2cr")
    }

    @Test
    void regularInvoiceViewableForB2B_FirmAt5CrExactly() {
        def party = new Party(
            name: "ABC Corp",
            type: PartyType.BOTH,
            gstNumber: "27AAPCT0139D1Z5"  // B2B
        )
        def t = new Transaction(
            party: party,
            type: TransactionType.SALE,
            quantity: 250.0G,
            rate: 100.0G,  // 25,000 total (amount irrelevant now)
            discountAmount: 0.0G
        )
        t.calculateAmount()
        // B2B with firm = ₹5cr exactly → regular invoice allowed (≤ 5cr)
        assertTrue(t.isRegularInvoiceViewable(new BigDecimal("50000000")), "B2B SALE allowed when firm = ₹5cr exactly")
    }

    // ===== NEGATIVE CASES: Invoice should NOT be viewable =====

    @Test
    void regularInvoiceNOTViewableForB2B_FirmOver5Cr() {
        def party = new Party(
            name: "ABC Corp",
            type: PartyType.BOTH,
            gstNumber: "27AAPCT0139D1Z5"  // B2B
        )
        def t = new Transaction(
            party: party,
            type: TransactionType.SALE,
            quantity: 600.0G,
            rate: 100.0G,  // Amount doesn't matter anymore
            discountAmount: 0.0G
        )
        t.calculateAmount()
        // B2B with firm > ₹5cr → regular invoice NOT allowed (requires e-Invoice)
        assertFalse(t.isRegularInvoiceViewable(new BigDecimal("100000000")), "B2B NOT allowed when firm ₹10cr (> ₹5cr)")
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
        assertFalse(t.isRegularInvoiceViewable(new BigDecimal("20000000")), "PURCHASE transactions (vendor invoices) should NOT show regular invoice button")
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
        assertFalse(t.isRegularInvoiceViewable(new BigDecimal("20000000")), "Even B2C PURCHASE should NOT show invoice (only SALE eligible)")
    }

    // ===== SPECIAL CASES =====

    @Test
    void regularInvoiceViewableForB2B_NullFirmTurnover() {
        def party = new Party(name: "ABC Corp", type: PartyType.BOTH, gstNumber: "27AAPCT0139D1Z5")
        def t = new Transaction(
            party: party,
            type: TransactionType.SALE,
            quantity: 100.0G,
            rate: 100.0G
        )
        t.calculateAmount()
        // Null firm turnover defaults to 0.0G → ≤ 5cr → invoice allowed
        assertTrue(t.isRegularInvoiceViewable(null), "B2B SALE with null firm turnover should show invoice (defaults to 0)")
    }

    @Test
    void regularInvoiceViewableAfterDiscount() {
        // Amount doesn't matter anymore; firm turnover is the determining factor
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
        t.calculateAmount()
        // B2B with firm < ₹5cr → regular invoice allowed (amount is irrelevant)
        assertTrue(t.isRegularInvoiceViewable(new BigDecimal("20000000")), "B2B SALE allowed when firm < ₹5cr (amount irrelevant now)")
    }
}
