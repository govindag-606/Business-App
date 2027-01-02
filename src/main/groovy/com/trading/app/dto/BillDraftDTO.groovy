package com.trading.app.dto

import com.trading.app.entity.ledger.TransactionType
import java.io.Serializable
import java.time.LocalDate

/**
 * Parsed bill (session-cached between upload and commit).
 * All fields nullable — extraction is best-effort, review screen fills gaps.
 */
class BillDraftDTO implements Serializable {
    String draftId
    TransactionType direction        // SALE if firm is seller, PURCHASE if firm is buyer
    String directionReason           // human-readable why direction was picked

    // Firm (our side) — validated against FirmSettings based on transaction direction
    String firmNameValidation        // "MATCH" / "MISMATCH" / "NOT_FOUND" — shown on review UI
    String firmNameValidationReason  // human-readable why validation passed/failed

    // Party (the OTHER side of the bill, not our firm)
    Long partyId                     // set if matched by GSTIN
    String partyName
    String partyGstin
    String partyState

    String invoiceNumber
    LocalDate invoiceDate
    BigDecimal billTotal = 0.0G

    List<LineDraft> lines = []

    List<String> warnings = []       // shown on review screen
    String rawText                   // raw PDF text (for the collapsed transparency panel)
    Long duplicateOfTransactionId    // set if this party has a bill with this number in the same financial year

    // Raw PDF kept in session so commit can persist it as the transaction's PRIMARY_BILL.
    // "View Invoice" streams this instead of the app-generated template.
    byte[] rawPdfBytes
    String rawPdfFilename
    String rawPdfContentType

    private boolean saving

    /** False when another click is already saving this bill. */
    synchronized boolean claim() {
        if (saving) return false
        return saving = true
    }
    synchronized void release() { saving = false }

    static class LineDraft implements Serializable {
        String rawName               // product name as printed on the HSN row
        String description           // continuation text on the row below (nullable)
        String hsn
        Long productId               // set if matched
        String matchedProductName    // resolved product name (from master)
        List<Long> suggestedIds = [] // products with a name or HSN code like it, best first
        BigDecimal quantity
        BigDecimal rate
        BigDecimal discount = 0.0G
        String unit                  // KG, MT ..., null when not printed
        String ask                   // what the bill leaves open, for the user to answer; null = nothing
        String serial                // number of the line on the bill
        boolean workedOut            // quantity x rate - discount gave the amount when it was read
        BigDecimal amount            // last amount on the line, usually with GST
        BigDecimal taxable           // amount before GST, as printed
        BigDecimal gstRate           // as printed on bill (if extractable)

        /** False when quantity x rate - discount is not what the bill says: one of them was probably read or typed wrongly. */
        boolean fits(BigDecimal quantity, BigDecimal rate, BigDecimal discount) {
            taxable == null || quantity == null || rate == null || (quantity * rate - (discount ?: 0.0G) - taxable).abs() <= 1.0G
        }
        boolean isDoubtful() { ask || !fits(quantity, rate, discount) }
    }
}
