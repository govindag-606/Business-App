package com.trading.app.util

import com.trading.app.entity.Party
import com.trading.app.entity.Transaction
import org.springframework.stereotype.Component
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

@Component
class InputValidator {

    private static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ISO_LOCAL_DATE

    /**
     * Validate and parse a LocalDate from a string.
     * @param dateStr Date string in ISO format (yyyy-MM-dd)
     * @return Parsed LocalDate
     * @throws RuntimeException if date is invalid or in the future
     */
    LocalDate validateLocalDate(String dateStr) {
        if (!dateStr || dateStr.trim().isEmpty()) {
            throw new RuntimeException("Date cannot be empty")
        }

        try {
            LocalDate date = LocalDate.parse(dateStr.trim(), DATE_FORMATTER)
            if (date.isAfter(LocalDate.now())) {
                throw new RuntimeException("Date cannot be in the future")
            }
            return date
        } catch (DateTimeParseException e) {
            throw new RuntimeException("Invalid date format. Use yyyy-MM-dd")
        }
    }

    /**
     * Validate a numeric amount.
     * @param amount Amount to validate
     * @param allowZero Whether zero is acceptable
     * @throws RuntimeException if amount is invalid
     */
    void validateAmount(BigDecimal amount, boolean allowZero = false) {
        if (amount == null) {
            throw new RuntimeException("Amount cannot be empty")
        }

        if (amount < 0) {
            throw new RuntimeException("Amount cannot be negative")
        }

        if (!allowZero && amount <= 0) {
            throw new RuntimeException("Amount must be greater than zero")
        }
    }

    /**
     * Validate a Party entity.
     * @param party Party to validate
     * @throws RuntimeException if party data is invalid
     */
    void validateParty(Party party) {
        if (!party) {
            throw new RuntimeException("Party object cannot be null")
        }

        if (!party.name || party.name.trim().isEmpty()) {
            throw new RuntimeException("Party name cannot be empty")
        }

        if (party.name.trim().length() < 2) {
            throw new RuntimeException("Party name must be at least 2 characters")
        }

        if (party.name.trim().length() > 255) {
            throw new RuntimeException("Party name cannot exceed 255 characters")
        }

        if (!party.type || party.type.trim().isEmpty()) {
            throw new RuntimeException("Party type must be specified")
        }

        String type = party.type.trim().toUpperCase()
        if (!(type in ['SUPPLIER', 'BUYER', 'BOTH'])) {
            throw new RuntimeException("Invalid party type. Must be SUPPLIER, BUYER, or BOTH")
        }
    }

    /**
     * Validate a Transaction entity.
     * @param transaction Transaction to validate
     * @throws RuntimeException if transaction data is invalid
     */
    void validateTransaction(Transaction transaction) {
        if (!transaction) {
            throw new RuntimeException("Transaction object cannot be null")
        }

        if (!transaction.party) {
            throw new RuntimeException("Party must be selected")
        }

        if (!transaction.type || transaction.type.trim().isEmpty()) {
            throw new RuntimeException("Transaction type must be specified")
        }

        String type = transaction.type.trim().toUpperCase()
        if (!(type in ['PURCHASE', 'SALE'])) {
            throw new RuntimeException("Invalid transaction type. Must be PURCHASE or SALE")
        }

        if (!transaction.transactionDate) {
            throw new RuntimeException("Transaction date cannot be empty")
        }

        if (transaction.transactionDate.isAfter(LocalDate.now())) {
            throw new RuntimeException("Transaction date cannot be in the future")
        }

        // Category-specific validation
        if (!transaction.transactionCategory) {
            throw new RuntimeException("Transaction category must be specified")
        }

        if (transaction.transactionCategory.toString() == 'STOCK') {
            // STOCK transactions require product, quantity, and rate
            if (!transaction.product) {
                throw new RuntimeException("Product must be selected for STOCK transactions")
            }

            if (!transaction.quantity || transaction.quantity <= 0) {
                throw new RuntimeException("Quantity must be greater than zero for STOCK transactions")
            }

            if (!transaction.rate || transaction.rate <= 0) {
                throw new RuntimeException("Rate must be greater than zero for STOCK transactions")
            }

            if (!transaction.amount || transaction.amount <= 0) {
                throw new RuntimeException("Amount must be greater than zero")
            }
        } else if (transaction.transactionCategory.toString() == 'CASH_ONLY') {
            // CASH_ONLY transactions: product is optional, amount is optional (can be zero)
            // Validation of payment amounts happens elsewhere
        }
    }

    /**
     * Validate a string is not empty.
     * @param value String to validate
     * @param fieldName Name of the field for error message
     * @throws RuntimeException if string is empty
     */
    void validateRequired(String value, String fieldName) {
        if (!value || value.trim().isEmpty()) {
            throw new RuntimeException("${fieldName} cannot be empty")
        }
    }

    /**
     * Validate string length constraints.
     * @param value String to validate
     * @param fieldName Name of the field for error message
     * @param maxLength Maximum allowed length
     * @throws RuntimeException if string exceeds max length
     */
    void validateStringLength(String value, String fieldName, int maxLength) {
        if (value && value.length() > maxLength) {
            throw new RuntimeException("${fieldName} cannot exceed ${maxLength} characters")
        }
    }

    /**
     * Validate an integer is within range.
     * @param value Value to validate
     * @param fieldName Name of the field for error message
     * @param min Minimum value (inclusive)
     * @param max Maximum value (inclusive)
     * @throws RuntimeException if value is out of range
     */
    void validateIntRange(Integer value, String fieldName, int min, int max) {
        if (value == null || value < min || value > max) {
            throw new RuntimeException("${fieldName} must be between ${min} and ${max}")
        }
    }

    /**
     * Validate a decimal is within range.
     * @param value Value to validate
     * @param fieldName Name of the field for error message
     * @param min Minimum value (inclusive)
     * @param max Maximum value (inclusive)
     * @throws RuntimeException if value is out of range
     */
    void validateDecimalRange(BigDecimal value, String fieldName, BigDecimal min, BigDecimal max) {
        if (value == null || value < min || value > max) {
            throw new RuntimeException("${fieldName} must be between ${min} and ${max}")
        }
    }
}
