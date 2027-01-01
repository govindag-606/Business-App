package com.trading.app.service

import org.springframework.stereotype.Service
import java.time.LocalDate

@Service
class TransactionExportValidator {

    // A missing bound means "no limit on that side", as in the transactions list filter.
    void validateDateRange(LocalDate fromDate, LocalDate toDate) {
        if (fromDate != null && toDate != null && fromDate.isAfter(toDate)) {
            throw new IllegalArgumentException("From date must be before or equal to to date")
        }
    }

    void validateFormat(String format) {
        if (!format || format.isEmpty()) {
            throw new IllegalArgumentException("Export format is required")
        }
        if (!["csv", "excel"].contains(format.toLowerCase())) {
            throw new IllegalArgumentException("Unsupported export format: $format")
        }
    }
}
