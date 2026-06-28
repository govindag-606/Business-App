package com.trading.app.service

import com.trading.app.dto.TransactionDTO
import com.trading.app.util.InputValidator
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import java.time.LocalDate

/**
 * Validates transaction export requests at the service boundary.
 * Ensures data quality and catches invalid requests early.
 */
@Service
class TransactionExportValidator {

    @Autowired InputValidator inputValidator

    /**
     * Validate export date range.
     * @param fromDate start date
     * @param toDate end date
     * @throws IllegalArgumentException if invalid
     */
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

    /**
     * Validate export request parameters.
     * @param format export format (csv, excel, etc)
     * @throws IllegalArgumentException if format not supported
     */
    void validateFormat(String format) {
        if (!format || format.isEmpty()) {
            throw new IllegalArgumentException("Export format is required")
        }

        if (!["csv", "excel"].contains(format.toLowerCase())) {
            throw new IllegalArgumentException("Unsupported export format: $format")
        }
    }

    /**
     * Validate transactions list is not empty.
     * Note: Empty export is allowed (just returns header row),
     * so this is optional validation.
     * @param transactions list to validate
     */
    void validateTransactionsNotEmpty(List<TransactionDTO> transactions) {
        if (transactions == null || transactions.isEmpty()) {
            // Not an error — some systems export empty periods
            // Callers can decide if empty export is acceptable
        }
    }
}
