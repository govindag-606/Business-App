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

    BigDecimal advanceLimit = 0.0         // Max advance we'll accept from this party (0 = unlimited)
    BigDecimal creditLimit = 0.0           // Max we'll allow them to owe us (0 = unlimited)

    @Version Long version = 0L
    Date dateCreated = new Date()
    Date lastUpdated = new Date()

    /**
     * Check if we can accept more advance from this party.
     */
    boolean canAcceptMoreAdvance(BigDecimal proposedAdvanceAmount) {
        if (advanceLimit == 0) return true  // 0 means unlimited
        BigDecimal currentAdvance = (advanceBalance > 0) ? advanceBalance : 0.0
        return (currentAdvance + proposedAdvanceAmount) <= advanceLimit
    }

    /**
     * Check if credit limit will be exceeded.
     */
    boolean canExtendMoreCredit(BigDecimal proposedDueAmount) {
        if (creditLimit == 0) return true   // 0 means unlimited
        BigDecimal currentDue = (currentBalance > 0) ? currentBalance : 0.0
        return (currentDue + proposedDueAmount) <= creditLimit
    }

    /**
     * Get advance headroom (how much more can be advanced).
     */
    BigDecimal getAdvanceHeadroom() {
        if (advanceLimit == 0) return BigDecimal.valueOf(Long.MAX_VALUE)
        BigDecimal currentAdvance = (advanceBalance > 0) ? advanceBalance : 0.0
        return advanceLimit - currentAdvance
    }

    /**
     * Get credit headroom (how much more credit can be extended).
     */
    BigDecimal getCreditHeadroom() {
        if (creditLimit == 0) return BigDecimal.valueOf(Long.MAX_VALUE)
        BigDecimal currentDue = (currentBalance > 0) ? currentBalance : 0.0
        return creditLimit - currentDue
    }
}
