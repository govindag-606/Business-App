package com.trading.app.service

import com.trading.app.entity.Product
import com.trading.app.entity.party.Party
import com.trading.app.entity.ledger.Transaction
import com.trading.app.repository.PartyRepository
import com.trading.app.repository.ProductRepository
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.regex.Pattern

@Service
@Transactional(readOnly = true)
class ImportValidationService {

    @Autowired PartyRepository partyRepository
    @Autowired ProductRepository productRepository

    private static final String HSN_PATTERN = '^\\d{4,8}$'  // 4-8 digits
    private static final String GSTIN_PATTERN = '^\\d{2}[A-Z]{5}\\d{4}[A-Z]{1}[A-Z\\d]{1}$'  // 15 chars
    private static final String PHONE_PATTERN = '^\\d{10}$'  // Exactly 10 digits (India)

    /**
     * Validate a list of parties for import.
     * Checks: duplicates, required fields, phone format, GSTIN format if provided.
     */
    ImportValidationResultDTO validatePartiesForImport(List<PartyImportDTO> parties) {
        def errors = []
        def warnings = []
        def duplicates = [:]

        parties.eachWithIndex { party, idx ->
            // Check required fields
            if (!party.name?.trim()) {
                errors << "Row ${idx + 1}: Party name is required"
            }
            if (!party.type?.trim()) {
                errors << "Row ${idx + 1}: Party type (SUPPLIER/BUYER/BOTH) is required"
            }

            // Check for duplicates within the import list
            if (party.name?.trim()) {
                String key = party.name.trim().toLowerCase()
                if (duplicates[key]) {
                    errors << "Row ${idx + 1}: Duplicate party name '${party.name}' (also on row ${duplicates[key]})"
                } else {
                    duplicates[key] = idx + 1
                }
            }

            // Check if party already exists in DB
            if (party.name?.trim()) {
                Party existing = partyRepository.findAll().find { it.name.equalsIgnoreCase(party.name.trim()) }
                if (existing) {
                    warnings << "Row ${idx + 1}: Party '${party.name}' already exists (will skip)"
                }
            }

            // Phone validation
            if (party.phone?.trim() && !party.phone.matches(PHONE_PATTERN)) {
                errors << "Row ${idx + 1}: Phone '${party.phone}' must be 10 digits"
            }

            // GSTIN validation (if provided)
            if (party.gstNumber?.trim() && !party.gstNumber.matches(GSTIN_PATTERN)) {
                errors << "Row ${idx + 1}: GSTIN '${party.gstNumber}' is invalid (15-char format)"
            }
        }

        return new ImportValidationResultDTO(
            isValid: errors.isEmpty(),
            errorCount: errors.size(),
            warningCount: warnings.size(),
            errors: errors,
            warnings: warnings,
            recordsToImport: parties.size() - warnings.size()
        )
    }

    /**
     * Validate a list of products for import.
     * Checks: duplicates, required fields, HSN format, GST rate 0-100.
     */
    ImportValidationResultDTO validateProductsForImport(List<ProductImportDTO> products) {
        def errors = []
        def warnings = []
        def duplicates = [:]

        products.eachWithIndex { product, idx ->
            // Required fields
            if (!product.name?.trim()) {
                errors << "Row ${idx + 1}: Product name is required"
            }
            if (!product.unit?.trim()) {
                errors << "Row ${idx + 1}: Unit is required"
            }

            // Duplicate check in import list
            if (product.name?.trim()) {
                String key = "${product.name.trim()}_${product.unit?.trim() ?: 'UNKNOWN'}".toLowerCase()
                if (duplicates[key]) {
                    errors << "Row ${idx + 1}: Duplicate product '${product.name}' (${product.unit}) (also on row ${duplicates[key]})"
                } else {
                    duplicates[key] = idx + 1
                }
            }

            // Check if exists
            if (product.name?.trim() && product.unit?.trim()) {
                Product existing = productRepository.findAll().find {
                    it.name.equalsIgnoreCase(product.name.trim()) && it.unit.equalsIgnoreCase(product.unit.trim())
                }
                if (existing) {
                    warnings << "Row ${idx + 1}: Product '${product.name}' (${product.unit}) already exists (will skip)"
                }
            }

            // HSN validation
            if (product.hsnCode?.trim() && !product.hsnCode.matches(HSN_PATTERN)) {
                errors << "Row ${idx + 1}: HSN '${product.hsnCode}' is invalid (4-8 digits)"
            }

            // GST rate validation
            if (product.gstRate != null) {
                if (product.gstRate < 0 || product.gstRate > 100) {
                    errors << "Row ${idx + 1}: GST rate ${product.gstRate}% must be 0-100"
                }
                if (![0, 5, 12, 18, 28].contains(product.gstRate)) {
                    warnings << "Row ${idx + 1}: GST rate ${product.gstRate}% is non-standard (expected 0,5,12,18,28)"
                }
            }

            // Stock validations
            if (product.openingStock != null && product.openingStock < 0) {
                errors << "Row ${idx + 1}: Opening stock cannot be negative"
            }
            if (product.minStockLevel != null && product.minStockLevel < 0) {
                errors << "Row ${idx + 1}: Minimum stock level cannot be negative"
            }
        }

        return new ImportValidationResultDTO(
            isValid: errors.isEmpty(),
            errorCount: errors.size(),
            warningCount: warnings.size(),
            errors: errors,
            warnings: warnings,
            recordsToImport: products.size() - warnings.size()
        )
    }

    /**
     * Validate a list of transactions for import.
     * Checks: required fields, date format, party/product exist, amounts positive.
     */
    ImportValidationResultDTO validateTransactionsForImport(List<TransactionImportDTO> transactions) {
        def errors = []
        def warnings = []

        List<Party> allParties = partyRepository.findAll()
        List<Product> allProducts = productRepository.findAll()

        transactions.eachWithIndex { txn, idx ->
            // Required fields
            if (!txn.partyName?.trim()) {
                errors << "Row ${idx + 1}: Party name is required"
            } else {
                // Verify party exists
                Party party = allParties.find { it.name.equalsIgnoreCase(txn.partyName.trim()) }
                if (!party) {
                    errors << "Row ${idx + 1}: Party '${txn.partyName}' not found"
                }
            }

            if (!txn.productName?.trim()) {
                errors << "Row ${idx + 1}: Product name is required"
            } else if (!txn.unit?.trim()) {
                errors << "Row ${idx + 1}: Product unit is required"
            } else {
                // Verify product exists
                Product product = allProducts.find {
                    it.name.equalsIgnoreCase(txn.productName.trim()) && it.unit.equalsIgnoreCase(txn.unit.trim())
                }
                if (!product) {
                    errors << "Row ${idx + 1}: Product '${txn.productName}' (${txn.unit}) not found"
                }
            }

            if (!txn.type?.trim()) {
                errors << "Row ${idx + 1}: Type (SALE/PURCHASE) is required"
            }

            // Amount validations
            if (txn.quantity == null || txn.quantity <= 0) {
                errors << "Row ${idx + 1}: Quantity must be > 0"
            }
            if (txn.rate == null || txn.rate <= 0) {
                errors << "Row ${idx + 1}: Rate must be > 0"
            }

            // Date validation (parse check)
            if (txn.transactionDate?.trim()) {
                try {
                    java.time.LocalDateTime.parse(txn.transactionDate.trim())
                } catch (Exception e) {
                    errors << "Row ${idx + 1}: Date format invalid (use ISO: yyyy-MM-ddTHH:mm:ss)"
                }
            }
        }

        return new ImportValidationResultDTO(
            isValid: errors.isEmpty(),
            errorCount: errors.size(),
            warningCount: warnings.size(),
            errors: errors,
            warnings: warnings,
            recordsToImport: transactions.size() - (errors.size() > 0 ? transactions.size() : 0)
        )
    }
}

// Import DTOs

class PartyImportDTO {
    String name
    String type  // SUPPLIER, BUYER, BOTH
    String category  // INDIVIDUAL, BUSINESS
    String phone
    String address
    String gstNumber
}

class ProductImportDTO {
    String name
    String unit
    BigDecimal openingStock
    BigDecimal openingStockRate
    BigDecimal gstRate
    String hsnCode
    BigDecimal minStockLevel
}

class TransactionImportDTO {
    String partyName
    String productName
    String unit
    BigDecimal quantity
    BigDecimal rate
    String type  // SALE, PURCHASE
    String transactionDate  // ISO format
    BigDecimal discountAmount
}

class ImportValidationResultDTO {
    boolean isValid
    int errorCount
    int warningCount
    List<String> errors
    List<String> warnings
    int recordsToImport

    @Override
    String toString() {
        """
Import Validation Summary
  Status:         ${isValid ? 'VALID' : 'INVALID'}
  Records Valid:  $recordsToImport
  Errors:         $errorCount
  Warnings:       $warningCount
        """.stripIndent()
    }
}
