package com.trading.app.service

import com.trading.app.entity.FirmSettings
import com.trading.app.entity.Product
import com.trading.app.entity.party.Party
import com.trading.app.entity.party.PartyType
import com.trading.app.entity.party.PartyCategory
import com.trading.app.entity.ledger.Transaction
import com.trading.app.entity.ledger.TransactionType
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Service
import org.springframework.beans.factory.annotation.Autowired
import jakarta.persistence.EntityManager

@Service
class GstCalculator {

    @Autowired FirmSettingsService firmSettingsService
    @Autowired EntityManager entityManager

    /**
     * Calculate GST breakdown for a transaction based on:
     * - Product's GST rate (0, 5, 12, 18, 28)
     * - Party type (B2B supplier/buyer vs B2C)
     * - State codes (intra-state CGST+SGST vs inter-state IGST)
     *
     * Returns a GstBreakdown (percentages, not rupees).
     * Caller applies these percentages to the taxable amount.
     */
    GstBreakdown calculateGst(Transaction transaction, Product product, Party party) {
        // If product is GST-exempt, return 0%
        if (product.gstRate == null || product.gstRate == 0.0G) {
            return GstBreakdown.EXEMPT
        }

        FirmSettings firm = firmSettingsService?.getSettings()
        if (firm == null) {
            // Safe default: assume intra-state, B2C with GST split
            BigDecimal halfRate = (product.gstRate / 2).setScale(2, java.math.RoundingMode.HALF_UP)
            return new GstBreakdown(
                sgst: halfRate,
                cgst: halfRate,
                igst: 0.0G,
                totalRate: product.gstRate.setScale(2, java.math.RoundingMode.HALF_UP)
            )
        }

        // Determine B2B vs B2C
        boolean isB2B = isB2BTransaction(party)

        // Determine intra-state vs inter-state
        boolean isSameState = isSameStateTransaction(party, firm)

        if (!isB2B) {
            // B2C: always split as SGST + CGST (even inter-state in B2C context)
            BigDecimal halfRate = (product.gstRate / 2).setScale(2, java.math.RoundingMode.HALF_UP)
            return new GstBreakdown(
                sgst: halfRate,
                cgst: halfRate,
                igst: 0.0G,
                totalRate: product.gstRate.setScale(2, java.math.RoundingMode.HALF_UP)
            )
        } else if (isSameState) {
            // B2B Intra-state: SGST + CGST split
            BigDecimal halfRate = (product.gstRate / 2).setScale(2, java.math.RoundingMode.HALF_UP)
            return new GstBreakdown(
                sgst: halfRate,
                cgst: halfRate,
                igst: 0.0G,
                totalRate: product.gstRate.setScale(2, java.math.RoundingMode.HALF_UP)
            )
        } else {
            // B2B Inter-state: IGST (unified)
            return new GstBreakdown(
                sgst: 0.0G,
                cgst: 0.0G,
                igst: product.gstRate,
                totalRate: product.gstRate
            )
        }
    }

    /**
     * Apply GST to a taxable amount and return the GST amount (in rupees).
     * taxableAmount = quantity * rate - discount
     */
    static BigDecimal calculateGstAmount(BigDecimal taxableAmount, BigDecimal gstRatePercent) {
        if (taxableAmount == null || taxableAmount == 0.0G) return 0.0G
        if (gstRatePercent == null || gstRatePercent == 0.0G) return 0.0G

        return (taxableAmount * gstRatePercent / 100).setScale(2, java.math.RoundingMode.HALF_UP)
    }

    /**
     * Determine if this is a B2B (business-to-business) transaction.
     * B2B = party.category is BUSINESS (registered business)
     * B2C = party.category is INDIVIDUAL (consumer)
     */
    private boolean isB2BTransaction(Party party) {
        if (party == null) return false
        return party.category == PartyCategory.BUSINESS
    }

    /**
     * Determine if party and firm are in the same state.
     * Extract state code from party's GSTIN (first 2 digits).
     * Compare against firm's stateCode. Defaults to intra-state if firm/codes missing.
     * NOTE: Unregistered parties (no GSTIN) default to intra-state (conservative for GST).
     */
    private boolean isSameStateTransaction(Party party, FirmSettings firm) {
        if (party == null || firm == null) return true  // Default to intra-state

        String partyStateCode = extractStateCodeFromParty(party)
        String firmStateCode = firm?.stateCode

        // If either code is missing/invalid, default to intra-state (safe: avoids IGST when SGST intended)
        if (partyStateCode == null || firmStateCode == null || partyStateCode.isEmpty() || firmStateCode.isEmpty()) {
            return true
        }

        return partyStateCode.equalsIgnoreCase(firmStateCode)
    }

    /**
     * Extract state code from party's GSTIN (if registered) or return null.
     * GSTIN format: NNSSNNNNNNNNNNC
     *   NN = state code (first 2 digits)
     *   SS = entity type
     *   ... rest ...
     *   C = check digit
     */
    private String extractStateCodeFromParty(Party party) {
        if (party.gstNumber == null || party.gstNumber.length() < 2) {
            return null
        }
        return party.gstNumber.substring(0, 2)
    }

    /**
     * For invoice line items (future feature), calculate total including GST.
     */
    BigDecimal calculateLineTotal(BigDecimal quantity, BigDecimal rate, BigDecimal discountAmount, GstBreakdown breakdown) {
        BigDecimal baseAmount = ((quantity ?: 0.0G) * (rate ?: 0.0G) - (discountAmount ?: 0.0G)).setScale(2, java.math.RoundingMode.HALF_UP)
        if (baseAmount < 0.0G) baseAmount = 0.0G

        BigDecimal gstAmount = calculateGstAmount(baseAmount, breakdown.totalRate)
        return (baseAmount + gstAmount).setScale(2, java.math.RoundingMode.HALF_UP)
    }
}

/**
 * DTO: GST breakdown by component (SGST, CGST, IGST)
 * All values are percentages (e.g., 9.0 = 9%)
 */
class GstBreakdown {
    BigDecimal sgst = 0.0G  // State GST (intra-state only)
    BigDecimal cgst = 0.0G  // Central GST (intra-state only)
    BigDecimal igst = 0.0G  // Integrated GST (inter-state only)
    BigDecimal totalRate = 0.0G

    static GstBreakdown EXEMPT = new GstBreakdown(sgst: 0.0G, cgst: 0.0G, igst: 0.0G, totalRate: 0.0G)

    boolean isExempt() {
        return totalRate == 0.0G
    }

    BigDecimal total() {
        return (sgst + cgst + igst).setScale(2, java.math.RoundingMode.HALF_UP)
    }

    @Override
    String toString() {
        if (isExempt()) return "EXEMPT"
        if (igst > 0) return "IGST ${igst}%"
        return "SGST ${sgst}% + CGST ${cgst}%"
    }
}
