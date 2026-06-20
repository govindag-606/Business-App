package com.trading.app.entity

import groovy.transform.ToString
import javax.persistence.*
import javax.persistence.Version

@Entity
@ToString(includeNames = true)
class Party {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    String name
    String contactPerson
    String phone
    String address

    String type // "SUPPLIER", "BUYER", "BOTH"

    // REMOVED: creditLimit
    BigDecimal openingBalance = 0.0  // Positive = they owe us, Negative = we owe them (from before app usage)
    BigDecimal currentBalance = 0.0

    BigDecimal advanceBalance = 0.0  // Positive = they paid us advance, Negative = we paid them advance

    @Version Long version = 0L
    Date dateCreated = new Date()
    Date lastUpdated = new Date()
}
