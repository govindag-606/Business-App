package com.trading.app.entity

import groovy.transform.ToString
import javax.persistence.*
import javax.validation.constraints.*

@Entity
@ToString(includeNames = true)
@Table(name = "product", uniqueConstraints = @UniqueConstraint(
    columnNames = ["name", "grade", "unit"],
    name = "uk_product_key"
))
class Product {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    @Version
    Long version = 0L

    @NotBlank(message = "Product name cannot be blank")
    @Size(min = 2, max = 255, message = "Product name must be between 2 and 255 characters")
    String name

    @NotBlank(message = "Product grade cannot be blank")
    @Size(max = 100, message = "Product grade cannot exceed 100 characters")
    String grade = "STANDARD"

    @NotBlank(message = "Product unit cannot be blank")
    @Size(max = 50, message = "Product unit cannot exceed 50 characters")
    String unit = "KG"

    @DecimalMin(value = "0", message = "Opening stock cannot be negative")
    BigDecimal openingStock = 0.0       // Stock quantity before app usage

    @DecimalMin(value = "0", message = "Opening stock rate cannot be negative")
    BigDecimal openingStockRate = 0.0   // Avg purchase price of that opening stock

    Date dateCreated = new Date()
    Date lastUpdated = new Date()

    @PrePersist
    void onPersist() {
        this.dateCreated = this.dateCreated ?: new Date()
        this.lastUpdated = new Date()
    }

    @PreUpdate
    void onUpdate() {
        this.lastUpdated = new Date()
    }
}
