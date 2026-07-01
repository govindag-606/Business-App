package com.trading.app.service

import org.springframework.stereotype.Service
import java.time.LocalDate

@Service
class TransactionExportValidator {

    void validateDateRange(LocalDate fromDate, LocalDate toDate) {
        if (fromDate == null || toDate == null) {
            throw new IllegalArgumentException("Both from date and to date are required")
        }
        if (fromDate.isAfter(toDate)) {
            throw new IllegalArgumentException("From date must be before or equal to to date")
        }
        if (toDate.isAfter(LocalDate.now())) {
            throw new IllegalArgumentException("To date cannot be in the future")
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
