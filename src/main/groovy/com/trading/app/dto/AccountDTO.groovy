package com.trading.app.dto

import com.trading.app.entity.Account
import com.trading.app.entity.AccountType
import java.io.Serializable

/**
 * Data Transfer Object for Account.
 * Used for account listings and dropdowns.
 */
class AccountDTO implements Serializable {
    Long id
    String name
    AccountType type
    String bankName
    String accountNumber
    String ifscCode
    BigDecimal openingBalance
    Boolean active
    Date dateCreated
    Date lastUpdated

    AccountDTO(Account account) {
        this.id = account.id
        this.name = account.name
        this.type = account.type
        this.bankName = account.bankName
        this.accountNumber = account.accountNumber
        this.ifscCode = account.ifscCode
        this.openingBalance = account.openingBalance
        this.active = account.active
        this.dateCreated = account.dateCreated
        this.lastUpdated = account.lastUpdated
    }
}
