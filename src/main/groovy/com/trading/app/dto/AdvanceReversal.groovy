package com.trading.app.dto

import com.trading.app.entity.party.Party
import com.trading.app.entity.ledger.TransactionType
import java.io.Serializable

/**
 * Represents an advance payment that needs to be reversed.
 * Returned by PaymentService when deleting/clearing advance payments;
 * consumed by TransactionService to orchestrate the reversal.
 */
class AdvanceReversal implements Serializable {
    final Party party
    final TransactionType transactionType
    final BigDecimal amount

    AdvanceReversal(Party party, TransactionType transactionType, BigDecimal amount) {
        this.party = party
        this.transactionType = transactionType
        this.amount = amount
    }
}
