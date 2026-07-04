package com.trading.app.dto

import com.trading.app.entity.party.Party
import com.trading.app.entity.party.PartyType
import java.io.Serializable

/**
 * Data Transfer Object for Party.
 * Decouples presentation layer from JPA entity.
 * Prevents lazy-loading errors and N+1 query issues.
 */
class PartyDTO implements Serializable {
    Long id
    String name
    String contactPerson
    String phone
    String address
    PartyType type
    BigDecimal currentBalance
    BigDecimal advanceReceived
    BigDecimal advanceGiven
    BigDecimal advanceLimit
    BigDecimal creditLimit
    BigDecimal advanceHeadroom
    BigDecimal creditHeadroom
    Date dateCreated
    Date lastUpdated

    PartyDTO(Party party) {
        this.id = party.id
        this.name = party.name
        this.contactPerson = party.contactPerson
        this.phone = party.phone
        this.address = party.address
        this.type = party.type
        this.currentBalance = party.currentBalance
        this.advanceReceived = party.advanceReceived
        this.advanceGiven = party.advanceGiven
        this.advanceLimit = party.advanceLimit
        this.creditLimit = party.creditLimit
        this.advanceHeadroom = party.advanceHeadroom
        this.creditHeadroom = party.creditHeadroom
        this.dateCreated = party.dateCreated
        this.lastUpdated = party.lastUpdated
    }

    /** Signed net balance for back-compat readers (templates). */
    BigDecimal getAdvanceBalance() {
        return (this.advanceReceived ?: 0.0G) - (this.advanceGiven ?: 0.0G)
    }

    Party toEntity() {
        def entity = new Party()
        entity.id = this.id
        entity.name = this.name
        entity.contactPerson = this.contactPerson
        entity.phone = this.phone
        entity.address = this.address
        entity.type = this.type
        entity.currentBalance = this.currentBalance
        entity.advanceReceived = this.advanceReceived ?: 0.0G
        entity.advanceGiven = this.advanceGiven ?: 0.0G
        entity.advanceLimit = this.advanceLimit
        entity.creditLimit = this.creditLimit
        entity.dateCreated = this.dateCreated
        entity.lastUpdated = this.lastUpdated
        return entity
    }
}
