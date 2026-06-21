package com.trading.app.entity

import groovy.transform.ToString
import javax.persistence.*
import javax.validation.constraints.*

@Entity
@ToString(includeNames = true)
class Product {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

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
}