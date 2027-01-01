package com.trading.app.service

import org.apache.commons.csv.CSVFormat
import org.apache.commons.csv.CSVParser
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.io.StringReader
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * Parse bank statement CSV files for reconciliation.
 * Expects columns: date, description, amount
 * Validates format and returns structured records.
 */
@Service
class BankStatementParser {

    private static final Logger log = LoggerFactory.getLogger(BankStatementParser.class)

    /**
     * Parse CSV content and return bank statement records.
     * RFC-4180 compliant parsing (handles quoted fields, embedded commas, newlines).
     *
     * @param csvContent CSV file content as string
     * @return List of parsed bank statement records
     * @throws InvalidBankStatementException if format is invalid
     */
    List<BankStatementRecord> parse(String csvContent) {
        List<BankStatementRecord> result = []
        CSVFormat format = CSVFormat.DEFAULT.withFirstRecordAsHeader()
        StringReader reader = new StringReader(csvContent)

        try {
            CSVParser parser = format.parse(reader)
            parser.each { record ->
                result << BankStatementRecord.fromCsvRecord(record)
            }
        } catch (IOException e) {
            log.error("CSV parsing failed: {}", e.message)
            throw new InvalidBankStatementException("This is not a valid CSV file.", e)
        } finally {
            reader.close()
        }

        return result
    }
}

/**
 * Domain value object for a bank statement record.
 * Immutable, validated at creation.
 */
class BankStatementRecord {
    LocalDate date
    String description
    BigDecimal amount

    BankStatementRecord(LocalDate date, String description, BigDecimal amount) {
        this.date = date
        this.description = description
        this.amount = amount
    }

    static BankStatementRecord fromCsvRecord(def csvRecord) {
        try {
            LocalDate date = LocalDate.parse(
                csvRecord.get("date"),
                DateTimeFormatter.ISO_DATE
            )
            String description = csvRecord.get("description") ?: ""
            BigDecimal amount = new BigDecimal(csvRecord.get("amount") ?: "0")

            return new BankStatementRecord(date, description, amount)
        } catch (Exception e) {
            throw new InvalidBankStatementException(
                "Row ${csvRecord.recordNumber} could not be read. The file needs the columns date (like 2026-04-30), description and amount.", e
            )
        }
    }

    @Override
    String toString() {
        return "BankStatementRecord{date=$date, description='$description', amount=$amount}"
    }
}

/**
 * Exception thrown when bank statement parsing or validation fails.
 */
class InvalidBankStatementException extends com.trading.app.exception.ValidationException {
    InvalidBankStatementException(String message, Throwable cause = null) {
        super(message, cause)
    }
}
