package com.trading.app.entity

import groovy.transform.ToString
import javax.persistence.*

@Entity
@ToString(includeNames = true)
class Product {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    String name
    String grade = "STANDARD"
    String unit = "KG"

    BigDecimal openingStock = 0.0       // Stock quantity before app usage
    BigDecimal openingStockRate = 0.0   // Avg purchase price of that opening stock

    Date dateCreated = new Date()
}