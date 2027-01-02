package com.trading.app.dto

import com.trading.app.entity.party.Party
import com.trading.app.entity.party.PartyType
import com.trading.app.entity.party.PartyCategory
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
    PartyCategory category
    BigDecimal currentBalance
    BigDecimal advanceReceived
    BigDecimal advanceGiven
    BigDecimal maxTransactionAmount
    String gstNumber
    Date dateCreated
    Date lastUpdated

    PartyDTO(Party party) {
        this.id = party.id
        this.name = party.name
        this.contactPerson = party.contactPerson
        this.phone = party.phone
        this.address = party.address
        this.type = party.type
        this.category = party.category
        this.currentBalance = party.currentBalance
        this.advanceReceived = party.advanceReceived
        this.advanceGiven = party.advanceGiven
        this.maxTransactionAmount = party.maxTransactionAmount
        this.gstNumber = party.gstNumber
        this.dateCreated = party.dateCreated
        this.lastUpdated = party.lastUpdated
    }

    /** Signed net balance for back-compat readers (templates). */
    BigDecimal getAdvanceBalance() {
        return (this.advanceReceived ?: 0.0G) - (this.advanceGiven ?: 0.0G)
    }

    /** What is open between us in one figure, as on the party's ledger: unpaid bills less advances. +ve = they owe us. */
    BigDecimal getNetBalance() {
        return (this.currentBalance ?: 0.0G) - getAdvanceBalance()
    }

    /** Is this party GST-registered? Determines which fields to show in UI. */
    boolean isRegistered() {
        return gstNumber != null && !gstNumber.trim().isEmpty()
    }

    Party toEntity() {
        def entity = new Party()
        entity.id = this.id
        entity.name = this.name
        entity.contactPerson = this.contactPerson
        entity.phone = this.phone
        entity.address = this.address
        entity.type = this.type
        entity.category = this.category ?: PartyCategory.INDIVIDUAL
        entity.currentBalance = this.currentBalance
        entity.advanceReceived = this.advanceReceived ?: 0.0G
        entity.advanceGiven = this.advanceGiven ?: 0.0G
        entity.maxTransactionAmount = this.maxTransactionAmount   // NULL = no cap; 0 = literal zero; X = cap
        entity.gstNumber = this.gstNumber
        entity.dateCreated = this.dateCreated
        entity.lastUpdated = this.lastUpdated
        return entity
    }
}
