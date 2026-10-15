package com.trading.app.entity

import groovy.transform.ToString
import jakarta.persistence.*
import jakarta.validation.constraints.*
import org.hibernate.annotations.TenantId
import org.springframework.format.annotation.DateTimeFormat

@Entity
@ToString(includeNames = true)
@Table(name = "product", uniqueConstraints = @UniqueConstraint(
    columnNames = ["owner_user_id", "name", "unit"],
    name = "uk_product_key"
))
class Product {

    @TenantId
    @Column(name = "owner_user_id")
    Long ownerUserId

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    @Version
    Long version = 0L

    @NotBlank(message = "Product name cannot be blank")
    @Size(min = 2, max = 255, message = "Product name must be between 2 and 255 characters")
    String name

    @NotBlank(message = "Product unit cannot be blank")
    @Size(max = 50, message = "Product unit cannot exceed 50 characters")
    String unit = "KG"

    @DecimalMin(value = "0", message = "Opening stock cannot be negative")
    BigDecimal openingStock = 0.0       // Stock quantity before app usage

    @DecimalMin(value = "0", message = "Opening stock rate cannot be negative")
    BigDecimal openingStockRate = 0.0   // Avg purchase price of that opening stock

    @DecimalMin(value = "0", message = "GST rate cannot be negative")
    @DecimalMax(value = "100", message = "GST rate cannot exceed 100")
    BigDecimal gstRate = 0.0G  // GST percentage (0, 5, 12, 18, 28); 0 = no GST on invoice

    @Column(length = 8)
    String hsnCode                      // HSN/SAC code printed on invoices (4–8 digits)

    @DecimalMin(value = "0", message = "Minimum stock cannot be negative")
    BigDecimal minStockLevel = null     // Alert threshold: null = disabled, 0 = alert when empty, N = alert when stock <= N

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    @Temporal(TemporalType.TIMESTAMP)
    Date dateCreated = new Date()
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    @Temporal(TemporalType.TIMESTAMP)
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
