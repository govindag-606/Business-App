package com.trading.app.service
import groovy.transform.PackageScope
import com.trading.app.exception.InvalidProductException

import com.trading.app.exception.ValidationException
import com.trading.app.entity.Product
import com.trading.app.repository.ProductRepository
import com.trading.app.repository.TransactionRepository
import com.trading.app.security.TenantContext
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class ProductService {

    @PackageScope final ProductRepository productRepository
    @PackageScope final InventoryService inventoryService
    @PackageScope final TransactionRepository transactionRepository

    ProductService(ProductRepository productRepository, InventoryService inventoryService, TransactionRepository transactionRepository) {
        this.productRepository = productRepository
        this.inventoryService = inventoryService
        this.transactionRepository = transactionRepository
    }

    /**
     * Create a new product with optional opening stock.
     * Atomically creates the product and initializes inventory if opening stock is provided.
     */
    @Transactional
    Product createProduct(Product product) {
        // Set tenant ID from current security context
        Long currentUserId = TenantContext.getUserId()
        if (currentUserId == null || currentUserId == -1L) {
            throw new IllegalStateException("No tenant context available for product creation")
        }
        product.ownerUserId = currentUserId

        def saved = productRepository.save(product)
        inventoryService.initialize(saved)
        return saved
    }

    Product getById(Long id) {
        productRepository.findById(id).orElseThrow { new InvalidProductException("Product not found: $id") }
    }

    /**
     * Get all products ordered by name.
     */
    List<Product> getAllProducts() {
        productRepository.findAllOrderByName()
    }

    /**
     * Update product details including opening stock.
     * Atomically updates product and recalculates inventory.
     */
    @Transactional
    Product updateProduct(Long id, Product details) {
        def product = getById(id)
        // Ensure tenant ID is set (should already exist, but set for safety)
        Long currentUserId = TenantContext.getUserId()
        if (currentUserId == null || currentUserId == -1L) {
            throw new IllegalStateException("No tenant context available for product update")
        }
        product.ownerUserId = currentUserId

        BigDecimal oldStock = product.openingStock     ?: 0.0G   // captured to detect an opening-stock change
        BigDecimal oldRate  = product.openingStockRate ?: 0.0G
        product.name             = details.name
        product.unit             = details.unit
        product.openingStock     = details.openingStock     ?: 0.0
        product.openingStockRate = details.openingStockRate ?: 0.0
        product.gstRate          = details.gstRate          ?: 0.0
        product.hsnCode          = details.hsnCode?.trim()  ?: null
        product.minStockLevel    = details.minStockLevel
        def saved = productRepository.save(product)
        inventoryService.recalculate(saved)
        // Re-post the voucher only when opening stock or rate changed.
        if (oldStock.compareTo(saved.openingStock ?: 0.0G) != 0 || oldRate.compareTo(saved.openingStockRate ?: 0.0G) != 0) {
            inventoryService.repostOpeningStockJournal(saved)
        }
        return saved
    }

    /**
     * Delete a product only if no transactions reference it.
     * Prevents orphaned transaction records.
     * @param id Product ID to delete
     * @throws BusinessRuleViolationException if transactions exist for this product
     */
    @Transactional
    void deleteProduct(Long id) {
        def product = getById(id)  // Verify product exists first

        // Check for any transactions using this product
        def existingTransactions = transactionRepository.findByProductId(id)
        if (!existingTransactions.empty) {
            throw new ValidationException(
                "Cannot delete product '${product.name}': ${existingTransactions.size()} transaction(s) reference it. " +
                "Delete or reassign those transactions first."
            )
        }

        // Delete inventory row first (FK constraint), then the product
        inventoryService.deleteByProduct(product)
        productRepository.deleteById(id)
    }

    Map getProductWiseSummary() {
        inventoryService.getProductWiseSummary()
    }

    Map<Long, BigDecimal> getQuantitiesByProductId(Collection<Long> productIds) {
        inventoryService.getQuantitiesByProductId(productIds)
    }
}
