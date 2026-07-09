package com.trading.app.service

import com.trading.app.entity.Product
import com.trading.app.repository.ProductRepository
import com.trading.app.repository.TransactionRepository
import com.trading.app.entity.ledger.TransactionType
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate

@Service
@Transactional(readOnly = true)
class StockAlertService {

    @Autowired ProductRepository productRepository
    @Autowired TransactionRepository transactionRepository

    /**
     * Get all products with stock below their minimum level.
     * Returns sorted by stock deficit (highest deficit first).
     */
    List<StockAlertDTO> getLowStockAlerts() {
        List<Product> allProducts = productRepository.findAll()
            .findAll { it.minStockLevel != null && it.minStockLevel > 0.0G }

        return allProducts
            .map { product ->
                BigDecimal currentStock = calculateCurrentStock(product)
                if (currentStock < product.minStockLevel) {
                    new StockAlertDTO(
                        productId: product.id,
                        productName: product.name,
                        unit: product.unit,
                        currentStock: currentStock,
                        minStockLevel: product.minStockLevel,
                        deficit: product.minStockLevel - currentStock,
                        severity: calculateSeverity(currentStock, product.minStockLevel)
                    )
                } else {
                    null
                }
            }
            .findAll { it != null }
            .sort { a, b -> b.deficit <=> a.deficit }  // High deficit first
    }

    /**
     * Get a single product's stock status.
     */
    StockStatusDTO getProductStockStatus(Long productId) {
        Product product = productRepository.findById(productId).orElse(null)
        if (product == null) return null

        BigDecimal currentStock = calculateCurrentStock(product)
        boolean isLowStock = product.minStockLevel != null && currentStock < product.minStockLevel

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

    /**
     * Calculate current stock for a product.
     * = opening stock + purchases - sales
     */
    BigDecimal calculateCurrentStock(Product product) {
        BigDecimal opening = product.openingStock ?: 0.0G

        BigDecimal purchases = transactionRepository.findAll()
            .findAll { it.type == TransactionType.PURCHASE && it.product?.id == product.id }
            .sum { it.quantity ?: 0.0G } ?: 0.0G

        BigDecimal sales = transactionRepository.findAll()
            .findAll { it.type == TransactionType.SALE && it.product?.id == product.id }
            .sum { it.quantity ?: 0.0G } ?: 0.0G

        return opening + purchases - sales
    }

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
