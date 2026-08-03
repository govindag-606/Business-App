package com.trading.app.service

import com.trading.app.dto.BillDraftDTO
import com.trading.app.dto.BillDraftDTO.LineDraft
import com.trading.app.entity.Product
import com.trading.app.exception.ValidationException
import com.trading.app.repository.PartyRepository
import com.trading.app.repository.ProductRepository
import com.trading.app.repository.TransactionRepository
import groovy.transform.PackageScope
import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.text.PDFTextStripper
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.multipart.MultipartFile

/**
 * Bill import — text-layer extraction from digital PDFs + regex parsing + master matching.
 * Parsing lives in BillTextParser (pure, testable); this class does I/O + repo lookups.
 */
@Service
class BillImportService {

    private static final Logger log = LoggerFactory.getLogger(BillImportService.class)

    @PackageScope final FirmSettingsService firmSettingsService
    @PackageScope final PartyRepository partyRepository
    @PackageScope final ProductRepository productRepository
    @PackageScope final TransactionRepository transactionRepository

    BillImportService(FirmSettingsService firmSettingsService,
                      PartyRepository partyRepository,
                      ProductRepository productRepository,
                      TransactionRepository transactionRepository) {
        this.firmSettingsService = firmSettingsService
        this.partyRepository = partyRepository
        this.productRepository = productRepository
        this.transactionRepository = transactionRepository
    }

    @Transactional(readOnly = true)
    BillDraftDTO parseBill(MultipartFile file) {
        validateFile(file)
        def firmSettings = firmSettingsService.getSettings()
        if (!firmSettings?.gstNumber?.trim()) {
            throw new ValidationException("Firm GSTIN not set. Configure it in Settings before importing bills.")
        }
        String text = extractText(file)
        if (!text?.trim()) {
            throw new ValidationException("Could not extract text from PDF. Is it a scanned image? Only digital PDFs are supported.")
        }

        BillDraftDTO draft
        try {
            draft = BillTextParser.parse(text, firmSettings.gstNumber.trim())
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw new ValidationException(e.message)
        }

        def lines = text.split(/\r?\n/) as List<String>
        validateFirmName(draft, firmSettings, lines)
        matchParty(draft)
        matchProducts(draft)
        checkDuplicateTransaction(draft)
        addWarnings(draft)
        return draft
    }

    /** Detect at scan time: same invoice number for the matched party → duplicate. Also warn for unmapped parties. */
    private void checkDuplicateTransaction(BillDraftDTO draft) {
        if (!draft.invoiceNumber?.trim()) return
        
        if (draft.partyId) {
            // Party is matched: check for exact duplicate (same invoice + same party)
            def dupes = transactionRepository.findByInvoiceNumberAndPartyId(
                draft.invoiceNumber.trim(), draft.partyId)
            if (!dupes.isEmpty()) {
                draft.duplicateOfTransactionId = dupes[0].id
                return
            }
        }
        
        // Also warn if same invoice exists for ANY party (could be duplicate with wrong party match)
        def allWithInvoice = transactionRepository.findByInvoiceNumber(draft.invoiceNumber.trim())
        if (!allWithInvoice.isEmpty()) {
            def partyName = allWithInvoice[0].party?.name ?: "unknown"
            draft.warnings << "Invoice number '${draft.invoiceNumber}' already exists (for party: ${partyName}). Verify this is not a duplicate."
        }
    }

    // ── PDF I/O ──────────────────────────────────────────────────────────────

    private void validateFile(MultipartFile file) {
        if (!file || file.empty) throw new ValidationException("No file uploaded")
        if (file.size > 5 * 1024 * 1024) throw new ValidationException("File exceeds 5MB limit")
        def ct = file.contentType ?: ""
        def name = file.originalFilename ?: ""
        if (!ct.equalsIgnoreCase("application/pdf") && !name.toLowerCase().endsWith(".pdf")) {
            throw new ValidationException("Only PDF files are supported")
        }
    }

    private String extractText(MultipartFile file) {
        PDDocument doc = null
        try {
            doc = Loader.loadPDF(file.bytes)
            if (doc.numberOfPages > 10) throw new ValidationException("PDF exceeds 10 pages limit")
            def stripper = new PDFTextStripper()
            stripper.sortByPosition = true
            // Page 1 only — GST invoices repeat original/duplicate/triplicate copies
            stripper.startPage = 1
            stripper.endPage = 1
            return stripper.getText(doc)
        } catch (ValidationException e) {
            throw e
        } catch (Exception e) {
            log.warn("PDF text extraction failed", e)
            throw new ValidationException("Could not read PDF: ${e.message}")
        } finally {
            doc?.close()
        }
    }

    // ── Firm validation ──────────────────────────────────────────────────────
    // Algorithm: Find OUR GSTIN on bill → extract firm name from that section → fuzzy match
    // Why: Works for any bill format (SALE, PURCHASE, any layout)

    private void validateFirmName(BillDraftDTO draft, def firmSettings, List<String> lines) {
        if (!firmSettings.firmName?.trim() || !firmSettings.gstNumber?.trim()) {
            draft.firmNameValidation = "NOT_FOUND"
            draft.firmNameValidationReason = "Firm name or GST not configured in Settings"
            return
        }

        String ourGstin = firmSettings.gstNumber.trim().toUpperCase()
        String ourGstinLine = lines.find { it.toUpperCase().contains(ourGstin) }

        if (!ourGstinLine) {
            draft.firmNameValidation = "NOT_FOUND"
            draft.firmNameValidationReason = "Your firm's GST (${ourGstin}) not found on this bill — this bill may not belong to your firm"
            draft.warnings << draft.firmNameValidationReason
            return
        }

        int gstLineIndex = lines.indexOf(ourGstinLine)
        String firmNameOnBill = null

        if (gstLineIndex > 0) {
            for (int i = gstLineIndex - 1; i >= Math.max(0, gstLineIndex - 5); i--) {
                def line = lines[i].trim()
                if (!line || line.length() < 3) continue
                if (looksLikeAddress(line)) continue

                // If line contains mixed content (firm name + header keywords), extract firm name part
                def cleanedLine = extractFirmNamePart(line)
                if (cleanedLine && !looksLikeLabel(cleanedLine) && !looksLikeHeader(cleanedLine)) {
                    firmNameOnBill = cleanedLine
                    break
                }
            }
        }

        if (!firmNameOnBill?.trim()) {
            draft.firmNameValidation = "NOT_FOUND"
            draft.firmNameValidationReason = "Firm name not found near your GST — you can edit it manually"
            return  // No warning added — user can type it in
        }

        // Fuzzy match: extracted name vs configured firm name
        if (BillTextParser.fuzzyNameMatch(firmNameOnBill, firmSettings.firmName)) {
            draft.firmNameValidation = "MATCH"
            draft.firmNameValidationReason = "Firm verified ✓"
        } else {
            // Mismatch but allow save (non-blocking warning, shown in card only, not in warnings list)
            draft.firmNameValidation = "MISMATCH"
            draft.firmNameValidationReason = "Bill: '${firmNameOnBill}' | Your firm: '${firmSettings.firmName}' — is this OK?"
            // Don't add to draft.warnings — avoid duplicate display
        }
    }

    private static boolean looksLikeAddress(String s) {
        // Lines with lots of numbers/punctuation are probably addresses, not company names
        int digitCount = s.replaceAll(/[^0-9]/, '').length()
        int totalLen = s.length()
        return totalLen > 0 && (digitCount > totalLen * 0.3)  // >30% digits = probably address
    }

    private static boolean looksLikeLabel(String s) {
        def t = s.toLowerCase()
        return t.endsWith(":") || t in [
            "gstin", "pan", "state", "phone", "email", "fssai", "cin",
            "invoice", "date", "amount", "total", "quantity", "rate"
        ]
    }

    private static boolean looksLikeHeader(String s) {
        // Skip bill header junk: "TAX INVOICE", "ORIGINAL", "FOR RECIPIENT", etc.
        def t = s.toUpperCase()
        return t in ["TAX INVOICE", "ORIGINAL", "FOR RECIPIENT", "DUPLICATE", "TRIPLICATE",
                     "TAX", "ORIGINAL FOR RECIPIENT"] ||
               t.matches(/.*\s{2,}.*/)  // Multiple spaces = probably spacing artifact
    }

    private static String extractFirmNamePart(String line) {
        // Extract firm name from mixed content like "M/S SHREE BANKEY BIHARI TRADERS Invoice #: Date:"
        // Split at header keywords and take the first part
        def headerKeywords = ["Invoice", "INVOICE", "Bill", "BILL", "GSTIN", "gstin"]
        String result = line
        for (String keyword : headerKeywords) {
            int pos = result.indexOf(keyword)
            if (pos > 0) {
                result = result.substring(0, pos).trim()
                break
            }
        }
        // Collapse PDF-artifact whitespace so downstream header check doesn't reject
        // legitimate firm names split by column-aligned spacing.
        return result.replaceAll(/\s+/, ' ').trim()
    }

    // ── Master matching ──────────────────────────────────────────────────────

    private void matchParty(BillDraftDTO draft) {
        // Primary: GSTIN match (B2B — deterministic).
        if (draft.partyGstin) {
            def hit = partyRepository.findByGstNumber(draft.partyGstin)
            if (hit.isPresent()) {
                draft.partyId = hit.get().id
                draft.partyName = hit.get().name
                return
            }
        }
        // Fallback: name match (case-insensitive, whitespace-normalised).
        // Needed for B2C parties (no GSTIN) — name is the unique key per owner.
        if (draft.partyName) {
            def all = partyRepository.findAll()
            def key = normaliseName(draft.partyName)
            def hit = all.find { normaliseName(it.name) == key }
            if (hit) {
                draft.partyId = hit.id
                draft.partyName = hit.name  // authoritative casing from DB
            }
        }
    }

    private static String normaliseName(String s) {
        return s ? s.trim().replaceAll(/\s+/, " ").toLowerCase() : ""
    }

    private void matchProducts(BillDraftDTO draft) {
        if (!draft.lines) return
        draft.lines.each { LineDraft line ->
            def byHsn = productRepository.findByHsnCode(line.hsn ?: "")
            Product hit = null
            if (byHsn.size() == 1) {
                hit = byHsn[0]
            } else if (byHsn.size() > 1 && line.rawName) {
                def keyword = line.rawName.toLowerCase().tokenize(" ")[0]
                hit = keyword ? byHsn.find { it.name?.toLowerCase()?.contains(keyword) } : byHsn[0]
                if (!hit) hit = byHsn[0]
            } else if (line.rawName) {
                def all = productRepository.findAll()
                hit = all.find { it.name?.equalsIgnoreCase(line.rawName) }
            }
            if (hit) {
                line.productId = hit.id
                line.matchedProductName = hit.name
                line.gstRate = hit.gstRate
                // ISSUE #4 FIX: Warn if matched product has no GST rate
                if (!line.gstRate) {
                    draft.warnings << "Product '${hit.name}' has no GST rate configured. Set the rate before finalizing."
                }
            }
        }
    }

    // ── Warnings for the review UI ──────────────────────────────────────────

    private void addWarnings(BillDraftDTO draft) {
        if (!draft.invoiceNumber) draft.warnings << "Invoice number not detected — enter manually."
        if (!draft.invoiceDate) draft.warnings << "Invoice date not detected — enter manually."
        if (!draft.partyName) draft.warnings << "Party name not detected — enter manually."
        if (draft.billTotal == null || draft.billTotal <= 0) draft.warnings << "Bill total not detected — verify manually."
        def unmatched = draft.lines.count { !it.productId }
        if (unmatched > 0) {
            draft.warnings << "${unmatched} line item(s) not matched to product master. Map or add product before committing."
        }
        // Sum vs total sanity: ±1% or ±₹5 tolerance
        if (draft.billTotal && draft.billTotal > 0 && draft.lines) {
            def sum = (draft.lines.sum { it.amount ?: 0.0G } ?: 0.0G) as BigDecimal
            def diff = (sum - draft.billTotal).abs()
            def tolerance = (draft.billTotal * 0.01G).max(5.0G)
            if (diff > tolerance) {
                draft.warnings << "Sum of line amounts (₹${sum}) differs from bill total (₹${draft.billTotal}). Common if bill has GST split across summary rows — verify the line you import matches the actual product line."
            }
        }
    }
}
