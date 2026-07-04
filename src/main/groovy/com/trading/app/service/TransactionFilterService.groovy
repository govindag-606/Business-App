package com.trading.app.service

import com.trading.app.dto.TransactionFilterCriteria
import com.trading.app.dto.TransactionDTO
import com.trading.app.entity.ledger.TransactionType
import org.springframework.stereotype.Service

/**
 * Centralizes transaction filtering logic. Eliminates duplicate filter code
 * across controllers by providing a single method that applies all filters
 * consistently.
 */
@Service
class TransactionFilterService {

    /**
     * Apply all filter criteria to a list of transactions.
     * Returns unmodified list if criteria is empty.
     */
    List<TransactionDTO> filter(List<TransactionDTO> transactions, TransactionFilterCriteria criteria) {
        if (criteria.isEmpty()) {
            return transactions
        }

        def result = transactions

        // Filter by date range
        if (criteria.fromDate && criteria.toDate) {
            result = result.findAll { txn ->
                def txnDate = txn.transactionDate.toLocalDate()
                !txnDate.isBefore(criteria.fromDate) && !txnDate.isAfter(criteria.toDate)
            }
        }

        // Filter by type
        if (criteria.type) {
            TransactionType filterType
            try { filterType = TransactionType.valueOf(criteria.type) }
            catch (IllegalArgumentException ignored) { filterType = null }
            if (filterType) {
                result = result.findAll { it.type == filterType }
            }
        }

        // Filter by party
        if (criteria.partyId) {
            result = result.findAll { it.partyId == criteria.partyId }
        }

        return result
    }
}
