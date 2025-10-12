package com.trading.app.entity

import groovy.transform.ToString
import javax.persistence.*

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
    BigDecimal currentBalance = 0.0

    Date dateCreated = new Date()
    Date lastUpdated = new Date()
}