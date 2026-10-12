package com.trading.app.util

import com.trading.app.entity.party.Party
import com.trading.app.entity.ledger.Transaction
import com.trading.app.entity.ledger.TransactionCategory
import com.trading.app.exception.ValidationException
import org.springframework.stereotype.Component
import java.time.LocalDate
import java.time.LocalDateTime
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
            throw new ValidationException("Date cannot be empty")
        }

        try {
            LocalDate date = LocalDate.parse(dateStr.trim(), DATE_FORMATTER)
            if (date.isAfter(LocalDate.now())) {
                throw new ValidationException("Date cannot be in the future")
            }
            return date
        } catch (DateTimeParseException e) {
            throw new ValidationException("Invalid date format. Use yyyy-MM-dd")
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
            throw new ValidationException("Amount cannot be empty")
        }

        if (amount < 0) {
            throw new ValidationException("Amount cannot be negative")
        }

        if (!allowZero && amount <= 0) {
            throw new ValidationException("Amount must be greater than zero")
        }
    }

    /**
     * Validate a Party entity.
     * @param party Party to validate
     * @throws RuntimeException if party data is invalid
     */
    void validateParty(Party party) {
        if (!party) {
            throw new ValidationException("Party object cannot be null")
        }

        if (!party.name || party.name.trim().isEmpty()) {
            throw new ValidationException("Party name cannot be empty")
        }

        if (party.name.trim().length() < 2) {
            throw new ValidationException("Party name must be at least 2 characters")
        }

        if (party.name.trim().length() > 255) {
            throw new ValidationException("Party name cannot exceed 255 characters")
        }

        // Party.type is now an enum (PartyType), not a string
        if (!party.type) {
            throw new ValidationException("Party type must be specified")
        }

        party.gstNumber = validateGstin(party.gstNumber)
    }

    private static final java.util.regex.Pattern GSTIN = ~/^[0-9]{2}[A-Z]{5}[0-9]{4}[A-Z][1-9A-Z]Z[0-9A-Z]$/

    /**
     * Normalize and validate an optional GSTIN.
     * @return trimmed, uppercased GSTIN, or null if blank
     * @throws ValidationException if non-blank and not a valid 15-char GSTIN
     */
    String validateGstin(String gstin) {
        def normalized = gstin?.trim()?.toUpperCase() ?: null
        if (normalized && !(normalized ==~ GSTIN)) {
            throw new ValidationException("Invalid GSTIN '${normalized}'. Expected 15-character format like 22AAAAA0000A1Z5")
        }
        return normalized
    }

    /**
     * Validate a Transaction entity.
     * @param transaction Transaction to validate
     * @throws RuntimeException if transaction data is invalid
     */
    void validateTransaction(Transaction transaction) {
        if (!transaction) {
            throw new ValidationException("Transaction object cannot be null")
        }

        if (!transaction.party) {
            throw new ValidationException("Party must be selected")
        }

        // Transaction.type is now an enum (TransactionType), not a string
        if (!transaction.type) {
            throw new ValidationException("Transaction type must be specified")
        }

        if (!transaction.transactionDate) {
            throw new ValidationException("Transaction date cannot be empty")
        }

        if (transaction.transactionDate.isAfter(LocalDateTime.now())) {
            throw new ValidationException("Transaction date cannot be in the future")
        }

        // Product/quantity/rate required unless CASH_ONLY transaction (no product/stock involved)
        if (transaction.transactionCategory != TransactionCategory.CASH_ONLY) {
            if (!transaction.product) {
                throw new ValidationException("Product must be selected for product-based transactions")
            }

            if (!transaction.quantity || transaction.quantity <= 0) {
                throw new ValidationException("Quantity must be greater than zero")
            }

            if (!transaction.rate || transaction.rate <= 0) {
                throw new ValidationException("Rate must be greater than zero")
            }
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
            throw new ValidationException("${fieldName} cannot be empty")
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
            throw new ValidationException("${fieldName} cannot exceed ${maxLength} characters")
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
            throw new ValidationException("${fieldName} must be between ${min} and ${max}")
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
            throw new ValidationException("${fieldName} must be between ${min} and ${max}")
        }
    }

    /**
     * Validate quantity for a transaction.
     * @param quantity Quantity to validate
     * @throws RuntimeException if quantity is invalid
     */
    void validateQuantity(BigDecimal quantity) {
        if (quantity == null || quantity <= 0) {
            throw new ValidationException("Quantity must be greater than zero")
        }
    }

    /**
     * Validate rate for a transaction.
     * @param rate Rate to validate
     * @throws RuntimeException if rate is invalid
     */
    void validateRate(BigDecimal rate) {
        if (rate == null || rate <= 0) {
            throw new ValidationException("Rate must be greater than zero")
        }
    }

    /**
     * Validate that an ID is non-null and positive.
     * @param id ID to validate
     * @param fieldName Human-readable field name for the error message (e.g. "party", "product")
     * @throws RuntimeException if id is null or non-positive
     */
    void validateId(Long id, String fieldName) {
        if (id == null || id <= 0) throw new ValidationException("Invalid ${fieldName} ID")
    }

    /**
     * Validate a Product entity.
     * @param product Product to validate
     * @throws RuntimeException if product data is invalid
     */
    void validateProduct(com.trading.app.entity.Product product) {
        if (!product) throw new ValidationException("Product object cannot be null")
        validateRequired(product.name, "Product name")
        validateStringLength(product.name, "Product name", 255)
        validateRequired(product.unit, "Product unit")
    }

    /**
     * Validate an Account entity.
     * BANK accounts must have a non-blank accountNumber.
     * @param account Account to validate
     * @throws RuntimeException if account data is invalid
     */
    void validateAccount(com.trading.app.entity.account.Account account) {
        if (!account) throw new ValidationException("Account object cannot be null")
        validateRequired(account.accountHolderName, "Account holder name")
        validateStringLength(account.accountHolderName, "Account holder name", 255)
        if (!account.type) throw new ValidationException("Account type must be specified")
        if (account.type == com.trading.app.entity.account.AccountType.BANK &&
            (!account.accountNumber || account.accountNumber.trim().isEmpty())) {
            throw new ValidationException("Account Number is required for Bank accounts.")
        }
    }

    /**
     * Validate a payment mode string (presence only — domain values vary by caller).
     * @param mode Payment mode string
     * @throws RuntimeException if blank
     */
    void validatePaymentMode(String mode) {
        if (!mode || mode.trim().isEmpty()) throw new ValidationException("Payment mode cannot be empty")
    }

    /**
     * Validate a payment type string. Must be one of the PaymentType enum values.
     * @param type Payment type string
     * @throws ValidationException if blank or not a valid PaymentType
     */
    void validatePaymentType(String type) {
        if (!type || type.trim().isEmpty()) throw new ValidationException("Payment type cannot be empty")
        def validTypes = com.trading.app.entity.ledger.PaymentType.values().collect { it.toString() }
        if (!validTypes.contains(type)) throw new ValidationException("Payment type must be one of: ${validTypes.join(', ')}")
    }

    /**
     * Validate string minimum length.
     * @param value String to validate
     * @param fieldName Name of the field for error message
     * @param minLength Minimum allowed length
     * @throws ValidationException if string is shorter than min
     */
    void validateStringMinLength(String value, String fieldName, int minLength) {
        if (value && value.trim().length() < minLength) {
            throw new ValidationException("${fieldName} must be at least ${minLength} characters")
        }
    }

    private static final java.util.regex.Pattern PHONE = ~/^(\+91[\s\-]?)?[6-9]\d{9}$/

    /**
     * Validate an optional phone number (10 digits, optionally with +91 prefix).
     * Accepts formats: 9876543210, +919876543210, +91-9876543210, +91 9876543210
     * @param phone Phone number to validate (can be null/blank)
     * @return trimmed phone number or null if blank
     * @throws ValidationException if non-blank and not valid 10-digit Indian phone format
     */
    String validatePhone(String phone) {
        def trimmed = phone?.trim() ?: null
        if (trimmed && !(trimmed ==~ PHONE)) {
            throw new ValidationException("Invalid phone number. Expected 10-digit Indian format: 9876543210 or +91-9876543210")
        }
        return trimmed
    }

    /**
     * Validate description field (3-500 chars).
     * @param description Description to validate
     * @param fieldName Name of the field for error message
     * @throws ValidationException if invalid
     */
    void validateDescription(String description, String fieldName = "Description") {
        if (description) {
            if (description.trim().length() < 3) {
                throw new ValidationException("${fieldName} must be at least 3 characters")
            }
            if (description.length() > 500) {
                throw new ValidationException("${fieldName} cannot exceed 500 characters")
            }
        }
    }
}
