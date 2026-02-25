package com.trading.app.service

import com.trading.app.entity.Product
import com.trading.app.repository.ProductRepository
import com.trading.app.repository.InventoryRepository
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate  // ADD THIS IMPORT

@Service
@Transactional
class ProductService {

    @Autowired ProductRepository productRepository
    @Autowired InventoryRepository inventoryRepository

    Product createProduct(Product product) {
        productRepository.save(product)
    }

    List<Product> getAllProducts() {
        productRepository.findAll()
    }

    // Product-wise stock summary
    Map getProductWiseStockSummary() {
        def inventory = inventoryRepository.findAll()
        def products = productRepository.findAll()

        def stockSummary = products.collect { product ->
            def inventoryItem = inventory.find { it.product.id == product.id }
            def stockValue = inventoryItem ? (inventoryItem.quantity * inventoryItem.averagePrice) : 0.0

            return [
                productName: product.name,
                grade: product.grade,
                unit: product.unit,
                quantity: inventoryItem?.quantity ?: 0.0,
                averagePrice: inventoryItem?.averagePrice ?: 0.0,
                stockValue: stockValue,
                lastUpdated: inventoryItem?.lastUpdated ?: LocalDate.now()  // This was causing the error
            ]
        }

        def totalValue = stockSummary.sum { it.stockValue } ?: 0.0
        def totalQuantity = stockSummary.sum { it.quantity } ?: 0.0

        return [
            stockSummary: stockSummary,
            totalValue: totalValue,
            totalQuantity: totalQuantity,
            totalProducts: products.size()
        ]
    }
}
