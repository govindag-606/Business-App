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

    Date dateCreated = new Date()
}