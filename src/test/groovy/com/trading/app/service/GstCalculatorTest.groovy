package com.trading.app.service

import com.trading.app.entity.FirmSettings
import com.trading.app.entity.Product
import com.trading.app.entity.party.Party
import com.trading.app.entity.party.PartyType
import com.trading.app.entity.party.PartyCategory
import com.trading.app.entity.ledger.Transaction
import com.trading.app.entity.ledger.TransactionType
import com.trading.app.repository.FirmSettingsRepository
import com.trading.app.repository.PartyRepository
import com.trading.app.repository.ProductRepository
import com.trading.app.security.TenantContext
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.DisplayName
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles
import org.springframework.transaction.annotation.Transactional
import jakarta.persistence.EntityManager

import static org.junit.jupiter.api.Assertions.*

@SpringBootTest
@ActiveProfiles("test")
@Transactional
@DisplayName("GST Calculator Tests")
class GstCalculatorTest {

    @Autowired GstCalculator gstCalculator
    @Autowired FirmSettingsService firmSettingsService
    @Autowired FirmSettingsRepository firmSettingsRepository
    @Autowired PartyRepository partyRepository
    @Autowired ProductRepository productRepository
    @Autowired EntityManager entityManager

    FirmSettings firmUP  // Uttar Pradesh, state code 09
    Party supplierSameState
    Party supplierDiffState
    Party buyerSameState
    Party individual

    @BeforeEach
    void setup() {
        // Setup firm in Uttar Pradesh (state code 09)
        // Note: must have ownerUserId for multi-tenant filter
        Long tenantId = TenantContext.getUserId()

        firmUP = new FirmSettings(
            ownerUserId: tenantId,
            firmName: "Test Trading UP",
            gstNumber: "09AABXX0001A1Z0",
            stateCode: "09",
            state: "UTTAR PRADESH"
        )
        firmSettingsService.saveSettings(firmUP)
        entityManager.flush()

        // Supplier in same state (GSTIN starts with 09 = UP)
        supplierSameState = new Party(
            ownerUserId: tenantId,
            name: "Supplier UP",
            type: PartyType.SUPPLIER,
            category: PartyCategory.BUSINESS,
            gstNumber: "09AABXX0002A1Z1"
        )
        partyRepository.save(supplierSameState)

        // Supplier in different state (GSTIN starts with 27 = MH)
        supplierDiffState = new Party(
            ownerUserId: tenantId,
            name: "Supplier MH",
            type: PartyType.SUPPLIER,
            category: PartyCategory.BUSINESS,
            gstNumber: "27AABXX0003A1Z2"
        )
        partyRepository.save(supplierDiffState)

        // Buyer (B2B)
        buyerSameState = new Party(
            ownerUserId: tenantId,
            name: "Buyer UP",
            type: PartyType.BUYER,
            category: PartyCategory.BUSINESS,
            gstNumber: "09AABXX0004A1Z3"
        )
        partyRepository.save(buyerSameState)

        // Individual (B2C)
        individual = new Party(
            ownerUserId: tenantId,
            name: "Individual Customer",
            type: PartyType.BUYER,
            category: PartyCategory.INDIVIDUAL
        )
        partyRepository.save(individual)

        entityManager.flush()
    }

    @Test
    @DisplayName("GST-exempt product returns EXEMPT breakdown")
    void testGstExemptProduct() {
        Long tenantId = TenantContext.getUserId()
        Product exemptProduct = new Product(ownerUserId: tenantId, name: "Exempt Item", gstRate: 0.0G, unit: "KG")
        productRepository.save(exemptProduct)
        entityManager.flush()

        Transaction txn = new Transaction(type: TransactionType.SALE)
        GstBreakdown breakdown = gstCalculator.calculateGst(txn, exemptProduct, individual)

        assertTrue(breakdown.isExempt())
        assertEquals(0.0G, breakdown.sgst)
        assertEquals(0.0G, breakdown.cgst)
        assertEquals(0.0G, breakdown.igst)
    }

    @Test
    @DisplayName("B2C intra-state: 18% GST splits to SGST 9% + CGST 9%")
    void testB2CIntraStateGst() {
        Long tenantId = TenantContext.getUserId()
        Product product = new Product(ownerUserId: tenantId, name: "Taxable Item", gstRate: 18.0G, unit: "KG")
        productRepository.save(product)
        entityManager.flush()

        Transaction txn = new Transaction(type: TransactionType.SALE)
        GstBreakdown breakdown = gstCalculator.calculateGst(txn, product, individual)

        assertFalse(breakdown.isExempt())
        assertEquals(9.00G, breakdown.sgst)
        assertEquals(9.00G, breakdown.cgst)
        assertEquals(0.0G, breakdown.igst)
        assertEquals(18.00G, breakdown.totalRate)
    }

    @Test
    @DisplayName("B2B intra-state same GSTIN state: 18% splits to SGST 9% + CGST 9%")
    void testB2BIntraStateGst() {
        Long tenantId = TenantContext.getUserId()
        Product product = new Product(ownerUserId: tenantId, name: "Taxable Item", gstRate: 18.0G, unit: "KG")
        productRepository.save(product)
        entityManager.flush()

        Transaction txn = new Transaction(type: TransactionType.SALE)
        GstBreakdown breakdown = gstCalculator.calculateGst(txn, product, supplierSameState)

        assertFalse(breakdown.isExempt())
        assertEquals(9.00G, breakdown.sgst)
        assertEquals(9.00G, breakdown.cgst)
        assertEquals(0.0G, breakdown.igst)
        assertEquals(18.00G, breakdown.totalRate)
    }

    @Test
    @DisplayName("B2B inter-state (different GSTIN state): 18% becomes IGST 18%")
    void testB2BInterStateGst() {
        Long tenantId = TenantContext.getUserId()
        Product product = new Product(ownerUserId: tenantId, name: "Taxable Item", gstRate: 18.0G, unit: "KG")
        productRepository.save(product)
        entityManager.flush()

        Transaction txn = new Transaction(type: TransactionType.SALE)
        GstBreakdown breakdown = gstCalculator.calculateGst(txn, product, supplierDiffState)

        assertFalse(breakdown.isExempt())
        assertEquals(0.0G, breakdown.sgst)
        assertEquals(0.0G, breakdown.cgst)
        assertEquals(18.0G, breakdown.igst)
        assertEquals(18.0G, breakdown.totalRate)
    }

    @Test
    @DisplayName("GST calculation: 5% on ₹1000 = ₹50")
    void testGstAmountCalculation() {
        BigDecimal taxableAmount = 1000.0G
        BigDecimal gstRate = 5.0G
        BigDecimal gst = gstCalculator.calculateGstAmount(taxableAmount, gstRate)

        assertEquals(0, gst.compareTo(50.00G))  // BigDecimal comparison
    }

    @Test
    @DisplayName("GST calculation with rounding: 12% on ₹333 = ₹39.96")
    void testGstAmountRounding() {
        BigDecimal taxableAmount = 333.0G
        BigDecimal gstRate = 12.0G
        BigDecimal gst = gstCalculator.calculateGstAmount(taxableAmount, gstRate)

        assertEquals(39.96G, gst)
    }

    @Test
    @DisplayName("Zero GST rate returns 0 rupees")
    void testZeroGstAmount() {
        BigDecimal gst = gstCalculator.calculateGstAmount(1000.0G, 0.0G)
        assertEquals(0.0G, gst)
    }

    @Test
    @DisplayName("Null amount or rate safely returns 0")
    void testNullGstAmount() {
        assertEquals(0.0G, gstCalculator.calculateGstAmount(null, 18.0G))
        assertEquals(0.0G, gstCalculator.calculateGstAmount(1000.0G, null))
        assertEquals(0.0G, gstCalculator.calculateGstAmount(null, null))
    }

    @Test
    @DisplayName("Line total includes base amount + GST")
    void testLineTotal() {
        Long tenantId = TenantContext.getUserId()
        Product product = new Product(ownerUserId: tenantId, name: "Item", gstRate: 18.0G, unit: "KG")
        productRepository.save(product)
        entityManager.flush()

        GstBreakdown breakdown = gstCalculator.calculateGst(null, product, individual)

        BigDecimal qty = 10.0G
        BigDecimal rate = 100.0G
        BigDecimal discount = 20.0G

        // Base: 10 * 100 - 20 = 980
        // GST: 980 * 18% = 176.40
        // Total: 980 + 176.40 = 1156.40
        BigDecimal total = gstCalculator.calculateLineTotal(qty, rate, discount, breakdown)
        assertEquals(1156.40G, total)
    }

    @Test
    @DisplayName("State code extraction from GSTIN: 09 from 09AABXX0002A1Z1")
    void testStateCodeExtractionFromGstin() {
        Long tenantId = TenantContext.getUserId()
        Product product = new Product(ownerUserId: tenantId, name: "Item", gstRate: 18.0G, unit: "KG")
        productRepository.save(product)
        entityManager.flush()

        Transaction txn = new Transaction(type: TransactionType.SALE)
        GstBreakdown breakdownSame = gstCalculator.calculateGst(txn, product, supplierSameState)
        GstBreakdown breakdownDiff = gstCalculator.calculateGst(txn, product, supplierDiffState)

        // Both are B2B, but different states
        assertTrue(breakdownSame.igst == 0.0G)  // Intra-state
        assertTrue(breakdownDiff.igst == 18.0G)  // Inter-state
    }

    @Test
    @DisplayName("Party without GSTIN defaults to intra-state")
    void testUnregisteredPartyDefaultsIntraState() {
        Long tenantId = TenantContext.getUserId()
        Party unregistered = new Party(
            ownerUserId: tenantId,
            name: "Unregistered Supplier",
            type: PartyType.SUPPLIER,
            category: PartyCategory.BUSINESS,
            gstNumber: null  // No GSTIN
        )
        partyRepository.save(unregistered)
        entityManager.flush()
        Product product = new Product(ownerUserId: tenantId, name: "Item", gstRate: 18.0G, unit: "KG")
        productRepository.save(product)
        entityManager.flush()

        Transaction txn = new Transaction(type: TransactionType.SALE)
        GstBreakdown breakdown = gstCalculator.calculateGst(txn, product, unregistered)

        // Should assume intra-state (safe default)
        assertEquals(9.00G, breakdown.sgst)
        assertEquals(9.00G, breakdown.cgst)
        assertEquals(0.0G, breakdown.igst)
    }

    @Test
    @DisplayName("5% GST (e.g., books): 5% splits to SGST 2.5% + CGST 2.5%")
    void testLowGstRate() {
        Long tenantId = TenantContext.getUserId()
        Product product = new Product(ownerUserId: tenantId, name: "Book", gstRate: 5.0G, unit: "UNIT")
        productRepository.save(product)
        entityManager.flush()

        Transaction txn = new Transaction(type: TransactionType.SALE)
        GstBreakdown breakdown = gstCalculator.calculateGst(txn, product, individual)

        assertEquals(2.50G, breakdown.sgst)
        assertEquals(2.50G, breakdown.cgst)
        assertEquals(0.0G, breakdown.igst)
    }

    @Test
    @DisplayName("28% GST (luxury goods): 28% splits to SGST 14% + CGST 14%")
    void testHighGstRate() {
        Long tenantId = TenantContext.getUserId()
        Product product = new Product(ownerUserId: tenantId, name: "Luxury Item", gstRate: 28.0G, unit: "UNIT")
        productRepository.save(product)
        entityManager.flush()

        Transaction txn = new Transaction(type: TransactionType.SALE)
        GstBreakdown breakdown = gstCalculator.calculateGst(txn, product, individual)

        assertEquals(14.00G, breakdown.sgst)
        assertEquals(14.00G, breakdown.cgst)
        assertEquals(0.0G, breakdown.igst)
    }

    @Test
    @DisplayName("Breakdown toString: EXEMPT, IGST %, or SGST+CGST")
    void testBreakdownStringRepresentation() {
        GstBreakdown exempt = GstBreakdown.EXEMPT
        GstBreakdown intraState = new GstBreakdown(sgst: 9.0G, cgst: 9.0G, igst: 0.0G, totalRate: 18.0G)
        GstBreakdown interState = new GstBreakdown(sgst: 0.0G, cgst: 0.0G, igst: 18.0G, totalRate: 18.0G)

        assertEquals("EXEMPT", exempt.toString())
        assertTrue(intraState.toString().contains("SGST 9") && intraState.toString().contains("CGST 9"))
        assertTrue(interState.toString().contains("IGST 18"))
    }
}
