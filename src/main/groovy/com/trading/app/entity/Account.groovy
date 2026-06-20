package com.trading.app.entity

import groovy.transform.ToString
import javax.persistence.*
import javax.persistence.Version

@Entity
@ToString(includeNames = true)
class Account {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    String name                  // e.g. "Cash in Hand", "SBI Current Account"
    String type                  // CASH, BANK
    String bankName              // for BANK type only
    String accountNumber         // for BANK type only
    String ifscCode              // for BANK type only

    BigDecimal openingBalance = 0.0

    Boolean active = true        // soft delete / deactivate

    @Version Long version = 0L
    Date dateCreated = new Date()
}
