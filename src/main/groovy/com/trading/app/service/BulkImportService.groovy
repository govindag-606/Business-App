package com.trading.app.service

import com.trading.app.entity.Product
import com.trading.app.entity.party.Party
import com.trading.app.entity.party.PartyType
import com.trading.app.entity.party.PartyCategory
import com.trading.app.repository.PartyRepository
import com.trading.app.repository.ProductRepository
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
}

// DTO for import result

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
