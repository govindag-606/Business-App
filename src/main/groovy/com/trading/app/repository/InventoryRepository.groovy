package com.trading.app.repository

import com.trading.app.entity.Inventory
import com.trading.app.entity.Product
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository
import jakarta.persistence.LockModeType

@Repository
interface InventoryRepository extends JpaRepository<Inventory, Long> {
    Inventory findByProduct(Product product)

    /**
     * Get all inventory items
     */
    List<Inventory> findAll()

    /**
     * Find all inventory items with products eagerly loaded (prevents N+1).
     */
    @Query("SELECT DISTINCT i FROM Inventory i LEFT JOIN FETCH i.product")
    List<Inventory> findAllWithProducts()

    /**
     * Find inventory by product with pessimistic WRITE lock.
     * Prevents concurrent quantity updates across sales/purchases.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT i FROM Inventory i WHERE i.product = :product")
    Optional<Inventory> findByProductForUpdate(@Param("product") Product product)

    /**
     * Find inventory by id with pessimistic WRITE lock.
     * Prevents race conditions on concurrent stock updates.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT i FROM Inventory i WHERE i.id = :id")
    Optional<Inventory> findByIdForUpdate(@Param("id") Long id)
}