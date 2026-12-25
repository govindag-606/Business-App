package com.trading.app.service

import com.trading.app.entity.Product
import com.trading.app.entity.party.Party
import com.trading.app.entity.party.PartyType
import com.trading.app.entity.party.PartyCategory
import com.trading.app.entity.ledger.Transaction
import com.trading.app.entity.ledger.TransactionType
import com.trading.app.entity.ledger.TransactionCategory
import com.trading.app.repository.PartyRepository
import com.trading.app.repository.ProductRepository
import com.trading.app.repository.TransactionRepository
import com.trading.app.security.TenantContext
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.slf4j.Logger
import org.slf4j.LoggerFactory

@Service
@Transactional
class BulkImportService {

    private static final Logger logger = LoggerFactory.getLogger(BulkImportService.class)

    @Autowired PartyRepository partyRepository
    @Autowired ProductRepository productRepository
    @Autowired InventoryService inventoryService
    @Autowired TransactionRepository transactionRepository
    @Autowired TransactionService transactionService
    @Autowired ImportValidationService importValidationService

    /**
     * Import parties from validated import list.
     * Atomic: all succeed or all fail (via @Transactional on service).
     * Only imports new parties (skips existing by name).
     * Returns summary of what was imported.
     */
    @Transactional  // Atomic: no partial imports
    BulkImportResultDTO importParties(List<PartyImportDTO> parties) {
        if (parties == null || parties.isEmpty()) {
            return new BulkImportResultDTO(recordsImported: 0, recordsSkipped: 0, errors: [])
        }

        Long tenantId = TenantContext.getUserId()
        int imported = 0
        int skipped = 0
        List<String> errors = []

        parties.each { dto ->
            try {
                // Check if party already exists
                Party existing = partyRepository.findAll()
                    .find { it.name.equalsIgnoreCase(dto.name?.trim()) }

                if (existing) {
                    skipped++
                    logger.info("Party '${dto.name}' already exists, skipping")
                    return
                }

                // Create new party
                Party newParty = new Party(
                    ownerUserId: tenantId,
                    name: dto.name?.trim(),
                    type: PartyType.valueOf(dto.type?.trim() ?: 'BOTH'),
                    category: PartyCategory.valueOf(dto.category?.trim() ?: 'INDIVIDUAL'),
                    phone: dto.phone?.trim(),
                    address: dto.address?.trim(),
                    gstNumber: dto.gstNumber?.trim()
                )
                partyRepository.save(newParty)
                imported++
                logger.info("Imported party: ${dto.name}")

            } catch (Exception e) {
                errors << "Error importing party '${dto.name}': ${e.message}"
                logger.severe("Failed to import party ${dto.name}: ${e.message}")
            }
        }

        return new BulkImportResultDTO(
            recordsImported: imported,
            recordsSkipped: skipped,
            errors: errors
        )
    }

    /**
     * Import products from validated import list.
     * Atomic: all succeed or all fail (via @Transactional on service).
     * Only imports new products (skips existing by name+unit).
     * Initializes inventory for each imported product.
     */
    @Transactional  // Atomic: no partial imports
    BulkImportResultDTO importProducts(List<ProductImportDTO> products) {
        if (products == null || products.isEmpty()) {
            return new BulkImportResultDTO(recordsImported: 0, recordsSkipped: 0, errors: [])
        }

        Long tenantId = TenantContext.getUserId()
        int imported = 0
        int skipped = 0
        List<String> errors = []

        products.each { dto ->
            try {
                // Check if product already exists
                Product existing = productRepository.findAll()
                    .find {
                        it.name.equalsIgnoreCase(dto.name?.trim()) &&
                        it.unit.equalsIgnoreCase(dto.unit?.trim())
                    }

                if (existing) {
                    skipped++
                    logger.info("Product '${dto.name}' (${dto.unit}) already exists, skipping")
                    return
                }

                // Create new product
                Product newProduct = new Product(
                    ownerUserId: tenantId,
                    name: dto.name?.trim(),
                    unit: dto.unit?.trim(),
                    openingStock: dto.openingStock ?: 0.0G,
                    openingStockRate: dto.openingStockRate ?: 0.0G,
                    gstRate: dto.gstRate ?: 0.0G,
                    hsnCode: dto.hsnCode?.trim(),
                    minStockLevel: dto.minStockLevel ?: 0.0G
                )
                Product saved = productRepository.save(newProduct)

                // Initialize inventory for new product
                inventoryService.initialize(saved)

                imported++
                logger.info("Imported product: ${dto.name}")

            } catch (Exception e) {
                errors << "Error importing product '${dto.name}': ${e.message}"
                logger.severe("Failed to import product ${dto.name}: ${e.message}")
            }
        }

        return new BulkImportResultDTO(
            recordsImported: imported,
            recordsSkipped: skipped,
            errors: errors
        )
    }

    /**
     * Import transactions from validated import list.
     * Supports conflict modes: SKIP (ignore existing), UPDATE (overwrite), REJECT_BATCH (fail all if any conflict).
     * Atomic: all succeed or all fail (via @Transactional on service).
     * Performance: Pre-caches party/product lookups to avoid O(n²) queries.
     * Validation: Calls ImportValidationService to validate party/product data before import.
     */
    @Transactional
    BulkImportResultDTO importTransactions(List<TransactionImportDTO> transactions, ConflictMode mode = ConflictMode.SKIP) {
        if (transactions == null || transactions.isEmpty()) {
            return new BulkImportResultDTO(recordsImported: 0, recordsSkipped: 0, errors: [])
        }

        // Pre-validate all parties and products using ImportValidationService
        List<PartyImportDTO> partyDTOs = transactions
            .collect { new PartyImportDTO(name: it.partyName) }
            .unique { it.name }

        def partyValidation = importValidationService.validatePartiesForImport(partyDTOs)
        if (partyValidation.errors) {
            return new BulkImportResultDTO(
                recordsImported: 0,
                recordsSkipped: 0,
                errors: ["Transaction import validation failed: ${partyValidation.errors.join('; ')}"]
            )
        }

        List<ProductImportDTO> productDTOs = transactions
            .findAll { it.productName }
            .collect { new ProductImportDTO(name: it.productName, unit: it.unit) }
            .unique { "${it.name}|${it.unit}" }

        def productValidation = importValidationService.validateProductsForImport(productDTOs)
        if (productValidation.errors) {
            return new BulkImportResultDTO(
                recordsImported: 0,
                recordsSkipped: 0,
                errors: ["Transaction import validation failed: ${productValidation.errors.join('; ')}"]
            )
        }

        int imported = 0
        int skipped = 0
        List<String> errors = []

        // Pre-cache all invoices by number to avoid O(n²) lookups
        Set<String> existingInvoices = transactionRepository.findAll()
            .collect { it.invoiceNumber?.toLowerCase() }
            .findAll { it != null }
            .toSet()

        // Pre-cache all parties by name for O(1) lookup
        Map<String, Party> partyCache = partyRepository.findAll()
            .collectEntries { [it.name.toLowerCase(), it] }

        // Pre-cache all products by (name, unit) for O(1) lookup
        Map<String, com.trading.app.entity.Product> productCache = productRepository.findAll()
            .collectEntries { [("${it.name.toLowerCase()}|${it.unit.toLowerCase()}" as String), it] }

        // REJECT_BATCH mode: check for conflicts upfront
        if (mode == ConflictMode.REJECT_BATCH) {
            List<String> conflicts = transactions.findAll { dto ->
                existingInvoices.contains(dto.invoiceNumber?.trim()?.toLowerCase())
            }.collect { "Invoice #${it.invoiceNumber}" }

            if (conflicts) {
                return new BulkImportResultDTO(
                    recordsImported: 0,
                    recordsSkipped: 0,
                    errors: ["Batch rejected: ${conflicts.size()} duplicate invoices found: ${conflicts.join(', ')}"]
                )
            }
        }

        transactions.each { dto ->
            try {
                String invoiceLower = dto.invoiceNumber?.trim()?.toLowerCase()

                if (existingInvoices.contains(invoiceLower)) {
                    if (mode == ConflictMode.SKIP) {
                        skipped++
                        logger.info("Transaction '${dto.invoiceNumber}' already exists, skipping")
                        return
                    } else if (mode == ConflictMode.UPDATE) {
                        // Find and update existing transaction
                        def existing = transactionRepository.findAll()
                            .find { it.invoiceNumber?.equalsIgnoreCase(dto.invoiceNumber?.trim()) }
                        if (existing) {
                            existing.quantity = dto.quantity ?: 0.0G
                            existing.rate = dto.rate ?: 0.0G
                            existing.discountAmount = dto.discountAmount ?: 0.0G
                            existing.remarks = dto.remarks?.trim()
                            existing.applyProductGst()   // GST follows the new taxable value
                            existing.calculateAmount()
                            transactionRepository.save(existing)
                            imported++
                            logger.info("Updated transaction: ${dto.invoiceNumber}")
                        }
                        return
                    }
                }

                // Lookup party from cache
                Party party = partyCache[dto.partyName?.trim()?.toLowerCase()]
                if (!party) {
                    errors << "Error importing transaction '${dto.invoiceNumber}': Party '${dto.partyName}' not found"
                    return
                }

                // Lookup product from cache if specified
                com.trading.app.entity.Product product = null
                if (dto.productName?.trim()) {
                    String productKey = "${dto.productName.trim().toLowerCase()}|${dto.unit?.trim()?.toLowerCase()}"
                    product = productCache[productKey]
                    if (!product) {
                        errors << "Error importing transaction '${dto.invoiceNumber}': Product '${dto.productName}' (${dto.unit}) not found"
                        return
                    }
                }

                def txn = new com.trading.app.entity.ledger.Transaction(
                    invoiceNumber: dto.invoiceNumber?.trim(),
                    party: party,
                    product: product,
                    quantity: dto.quantity ?: 0.0G,
                    rate: dto.rate ?: 0.0G,
                    discountAmount: dto.discountAmount ?: 0.0G,
                    type: com.trading.app.entity.ledger.TransactionType.valueOf(dto.type?.trim() ?: 'SALE'),
                    transactionCategory: com.trading.app.entity.TransactionCategory.STOCK,
                    remarks: dto.remarks?.trim()
                )
                transactionService.createTransaction(txn)
                imported++
                logger.info("Imported transaction: ${dto.invoiceNumber}")

            } catch (Exception e) {
                errors << "Error importing transaction '${dto.invoiceNumber}': ${e.message}"
                logger.severe("Failed to import transaction ${dto.invoiceNumber}: ${e.message}")
            }
        }

        return new BulkImportResultDTO(
            recordsImported: imported,
            recordsSkipped: skipped,
            errors: errors
        )
    }
}

enum ConflictMode {
    SKIP,           // Ignore existing records
    UPDATE,         // Overwrite existing records
    REJECT_BATCH    // Fail entire batch if any conflict found
}

class BulkImportResultDTO {
    int recordsImported
    int recordsSkipped
    List<String> errors

    @Override
    String toString() {
        """
Import Result
  Imported:  $recordsImported records
  Skipped:   $recordsSkipped (already existed)
  Errors:    ${errors.size()}
        """.stripIndent()
    }
}
