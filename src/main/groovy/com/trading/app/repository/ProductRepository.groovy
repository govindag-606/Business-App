package com.trading.app.repository

import com.trading.app.entity.Product
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository

@Repository
interface ProductRepository extends JpaRepository<Product, Long> {
    /**
     * Find products by name pattern (case-insensitive).
     * Returns all product attributes for list views.
     */
    List<Product> findByNameContainingIgnoreCase(String name)

    /**
     * Find all products ordered by name.
     * Use for dropdowns and product listings.
     */
    @Query("SELECT p FROM Product p ORDER BY p.name ASC")
    List<Product> findAllOrderByName()

    /**
     * Find products by grade.
     * Groups products by quality/grade for inventory management.
     */
    @Query("SELECT p FROM Product p WHERE p.grade = :grade ORDER BY p.name ASC")
    List<Product> findByGradeOrderByName(@Param("grade") String grade)

    @Query("SELECT p FROM Product p WHERE LOWER(p.name) LIKE LOWER(CONCAT('%', :query, '%')) ESCAPE '\\' ORDER BY p.dateCreated DESC")
    List<Product> searchByQuery(@Param("query") String query)
}