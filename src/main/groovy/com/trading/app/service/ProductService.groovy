package com.trading.app.service

import com.trading.app.entity.Product
import com.trading.app.repository.ProductRepository
import com.trading.app.repository.TransactionRepository
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
@Transactional
class ProductService {

    @Autowired ProductRepository     productRepository
    @Autowired InventoryService      inventoryService
    @Autowired TransactionRepository transactionRepository

    Product createProduct(Product product) {
        def saved = productRepository.save(product)
        inventoryService.initialize(saved)
        return saved
    }

    Product getById(Long id) {
        productRepository.findById(id).orElseThrow { new RuntimeException("Product not found: $id") }
    }

    List<Product> getAllProducts() {
        productRepository.findAll()
    }

    Product updateProduct(Long id, Product details) {
        def product = getById(id)
        product.name             = details.name
        product.grade            = details.grade
        product.unit             = details.unit
        product.openingStock     = details.openingStock     ?: 0.0
        product.openingStockRate = details.openingStockRate ?: 0.0
        def saved = productRepository.save(product)
        inventoryService.recalculate(saved)
        return saved
    }

    void deleteProduct(Long id) {
        def existing = transactionRepository.findByProductId(id)
        if (!existing.empty)
            throw new RuntimeException("Cannot delete product: ${existing.size()} transaction(s) exist. Delete or reassign those first.")
        productRepository.deleteById(id)
    }

    Map getProductWiseSummary() {
        inventoryService.getProductWiseSummary()
    }
}
