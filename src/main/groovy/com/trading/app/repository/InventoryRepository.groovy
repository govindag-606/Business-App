package com.trading.app.repository

import com.trading.app.entity.Inventory
import com.trading.app.entity.Product
import org.springframework.data.jpa.repository.EntityGraph
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository
import jakarta.persistence.LockModeType

@Repository
interface InventoryRepository extends JpaRepository<Inventory, Long> {
    Inventory findByProduct(Product product)

    // Only the number: loading the row here would leave an old copy in the way when it is locked and changed later on.
    @Query("SELECT i.quantity FROM Inventory i WHERE i.product = :product")
    BigDecimal findQuantity(@Param("product") Product product)

    /**
     * Get all inventory items
     */
    @EntityGraph(attributePaths = ["product"])   // one join, not one select per product
    List<Inventory> findAll()

    @EntityGraph(attributePaths = ["product"])
    List<Inventory> findByStockValueIsNull()

    @EntityGraph(attributePaths = ["product"])
    List<Inventory> findByProductIdIn(Collection<Long> productIds)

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