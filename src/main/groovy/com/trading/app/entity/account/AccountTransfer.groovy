package com.trading.app.entity.account

import com.trading.app.entity.MoneyMovement
import groovy.transform.ToString
import jakarta.persistence.*
import jakarta.validation.constraints.*
import java.time.LocalDate

@Entity
@ToString(includeNames = true)
@Table(name = "account_transfer")
class AccountTransfer extends MoneyMovement {

    @NotNull(message = "From account must be specified")
    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "from_account_id")
    Account fromAccount

    @NotNull(message = "To account must be specified")
    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "to_account_id")
    Account toAccount

    @NotNull(message = "Transfer date cannot be null")
    @PastOrPresent(message = "Transfer date cannot be in the future")
    LocalDate transferDate = LocalDate.now()

    @PrePersist
    void onPersist() {
        this.dateCreated = this.dateCreated ?: new Date()
        this.lastUpdated = new Date()
    }

    @PreUpdate
    void onUpdate() {
        this.lastUpdated = new Date()
    }
}
