package com.trading.app.dto

import java.time.LocalDate

/**
 * Filter criteria for transaction queries. Eliminates duplicate filtering logic
 * across controllers by centralizing filter parsing and validation.
 */
class TransactionFilterCriteria {
    String type
    Long partyId
    LocalDate fromDate
    LocalDate toDate
    String financialYear

    boolean isEmpty() {
        !type && !partyId && !fromDate && !toDate && !financialYear
    }
}
