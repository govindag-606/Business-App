package com.trading.app.service

import com.trading.app.entity.Product
import com.trading.app.entity.Inventory
import com.trading.app.repository.ProductRepository
import com.trading.app.repository.InventoryRepository
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
@Transactional(readOnly = true)
class StockAlertService {

    @Autowired ProductRepository productRepository
    @Autowired InventoryRepository inventoryRepository

    /**
     * Get all products with stock below their minimum level.
     * Starts from Product side so products with no Inventory row (zero stock) still trigger alerts.
     * Returns sorted by stock deficit (highest deficit first).
     */
    List<StockAlertDTO> getLowStockAlerts() {
        // Build inventory map once to avoid N+1; products with no row default to 0 stock
        Map<Long, BigDecimal> stockByProductId = inventoryRepository.findAll()
            .collectEntries { inv -> [inv.product?.id, inv.quantity ?: 0.0G] }

        return productRepository.findAll()
            .findAll { p -> p.minStockLevel != null }
            .findAll { p -> (stockByProductId[p.id] ?: 0.0G) <= p.minStockLevel }
            .collect { p ->
                BigDecimal stock = stockByProductId[p.id] ?: 0.0G
                new StockAlertDTO(
                    productId: p.id,
                    productName: p.name,
                    unit: p.unit,
                    currentStock: stock,
                    minStockLevel: p.minStockLevel,
                    deficit: p.minStockLevel - stock,
                    severity: calculateSeverity(stock, p.minStockLevel)
                )
            }
            .sort { a, b -> b.deficit <=> a.deficit }  // High deficit first
    }

    /**
     * Get a single product's stock status using pre-calculated Inventory.quantity.
     */
    StockStatusDTO getProductStockStatus(Long productId) {
        Product product = productRepository.findById(productId).orElse(null)
        if (product == null) return null

        // Use pre-calculated inventory quantity (O(1) lookup)
        Inventory inventory = inventoryRepository.findByProduct(product)
        BigDecimal currentStock = inventory?.quantity ?: 0.0G
        boolean isLowStock = product.minStockLevel != null && currentStock <= product.minStockLevel

        return new StockStatusDTO(
            productId: product.id,
            productName: product.name,
            unit: product.unit,
            currentStock: currentStock,
            minStockLevel: product.minStockLevel ?: 0.0G,
            isLowStock: isLowStock,
            deficit: isLowStock ? (product.minStockLevel - currentStock) : 0.0G,
            percentOfMin: product.minStockLevel > 0 ? ((currentStock / product.minStockLevel) * 100).setScale(1, java.math.RoundingMode.HALF_UP) : 0.0G
        )
    }

    // NOTE: calculateCurrentStock() removed - now using pre-calculated Inventory.quantity
    // This avoids O(N²) recalculation and leverages InventoryService's accurate tracking

    /**
     * Determine alert severity: CRITICAL (< 25% of min), WARNING (25-75%), OK (> 75%)
     */
    private String calculateSeverity(BigDecimal current, BigDecimal minLevel) {
        if (minLevel == 0.0G) return "OK"
        BigDecimal percent = (current / minLevel) * 100
        if (percent < 25.0G) return "CRITICAL"
        if (percent < 75.0G) return "WARNING"
        return "OK"
    }
}

// DTOs

class StockAlertDTO {
    Long productId
    String productName
    String unit
    BigDecimal currentStock
    BigDecimal minStockLevel
    BigDecimal deficit  // How much under the minimum
    String severity  // CRITICAL, WARNING, OK

    @Override
    String toString() {
        "$productName: $currentStock $unit (min: $minStockLevel, deficit: $deficit) [$severity]"
    }
}

class StockStatusDTO {
    Long productId
    String productName
    String unit
    BigDecimal currentStock
    BigDecimal minStockLevel
    boolean isLowStock
    BigDecimal deficit
    BigDecimal percentOfMin  // Current as % of minimum (0-100+)

    @Override
    String toString() {
        """
$productName
  Current Stock:    $currentStock $unit
  Minimum Level:    $minStockLevel $unit
  Status:           ${isLowStock ? 'LOW' : 'OK'}
  Coverage:         ${percentOfMin}% of minimum
        """.stripIndent()
    }
}
