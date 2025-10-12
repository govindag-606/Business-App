package com.trading.app.repository

import com.trading.app.entity.Inventory
import com.trading.app.entity.Product
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.stereotype.Repository

@Repository
interface InventoryRepository extends JpaRepository<Inventory, Long> {
    Inventory findByProduct(Product product)

    // ADD THIS METHOD - Get all inventory items
    List<Inventory> findAll()
}