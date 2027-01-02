package com.trading.app.service
import groovy.transform.PackageScope
import com.trading.app.exception.ValidationException

import com.trading.app.entity.party.Party
import com.trading.app.entity.Product
import com.trading.app.entity.ledger.Transaction
import com.trading.app.entity.ledger.TransactionType
import com.trading.app.repository.TransactionRepository
import com.trading.app.util.FinancialYears
import org.springframework.stereotype.Component

@Component
class TransactionValidator {

    @PackageScope final AdvanceBalanceCalculator advanceBalanceCalculator

    @PackageScope final TransactionRepository transactionRepository

    TransactionValidator(AdvanceBalanceCalculator advanceBalanceCalculator, TransactionRepository transactionRepository) {
        this.advanceBalanceCalculator = advanceBalanceCalculator
        this.transactionRepository = transactionRepository
    }

    /** A number typed on a sale is printed on the tax invoice, so a year has it once. before: the bill as it was, null for a new one. */
    void validateSaleNumber(Transaction sale, Transaction before = null) {
        String number = sale.invoiceNumber?.trim()
        if (sale.type != TransactionType.SALE || !number) return
        String year = FinancialYears.labelOf(sale.transactionDate.toLocalDate())
        if (before?.type == TransactionType.SALE && number.equalsIgnoreCase(before.invoiceNumber?.trim()) && yearOf(before) == year) return
        if (number ==~ /\d{4}-\d{2}\/\d+/) {
            throw new ValidationException("${number} looks like a number the app gives by itself. Leave the bill number blank to get the next one, or type your own in another form.")
        }
        if (transactionRepository.findByCancelledAtIsNullAndInvoiceNumberIgnoreCase(number).any { it.type == TransactionType.SALE && yearOf(it) == year && it.id != before?.id && !onOnePaper(it, before) }) {
            throw new ValidationException("Another sale of ${year} already has the bill number ${number}. Type another number, or leave it blank to get the next one.")
        }
    }

    private static String yearOf(Transaction bill) { bill.financialYear ?: FinancialYears.labelOf(bill.transactionDate.toLocalDate()) }

    /** Bill import saves one row per product, all within a moment: a misread number is put right on one row after the other. */
    private static boolean onOnePaper(Transaction other, Transaction before) {
        before?.invoiceNumber?.trim() && other.party?.id == before.party?.id && other.customerName == before.customerName &&
            other.dateCreated && before.dateCreated && Math.abs(other.dateCreated.time - before.dateCreated.time) < 5_000
    }

    void validateTransactionType(String type) {
        if (!type || type.trim().isEmpty()) {
            throw new ValidationException("Transaction type must be specified")
        }
        try {
            TransactionType.valueOf(type)
        } catch (IllegalArgumentException ignored) {
            throw new ValidationException("Transaction type must be PURCHASE or SALE")
        }
    }

    void validateInitialPayment(BigDecimal paidAmount, BigDecimal totalAmount) {
        if (paidAmount == null) return
        if (paidAmount < 0) {
            throw new ValidationException("Initial payment cannot be negative")
        }
        if (totalAmount != null && totalAmount > 0 && paidAmount > totalAmount) {
            throw new ValidationException(
                "Initial payment (₹${paidAmount}) cannot exceed transaction amount (₹${totalAmount})."
            )
        }
    }

    void validateAdvanceAmount(Party party, String transactionType,
                               BigDecimal advanceAmount, BigDecimal totalAmount,
                               BigDecimal paidAmount) {
        BigDecimal usable = advanceBalanceCalculator.calculateUsableAdvance(party, transactionType)
        BigDecimal remaining = (totalAmount ?: 0.0) - (paidAmount ?: 0.0)
        advanceBalanceCalculator.validateAdvanceAmount(advanceAmount, usable, remaining, party)
    }

    void validateStock(Product product, BigDecimal allowed, BigDecimal requested) {
        if (product == null) return
        if (requested == null || requested <= 0) {
            throw new ValidationException("Quantity must be greater than zero")
        }
        if (requested > (allowed ?: 0.0)) {
            throw new ValidationException(
                "Insufficient stock for '${product.name}': requested ${requested} ${product.unit}, " +
                "but only ${allowed ?: 0.0} ${product.unit} available."
            )
        }
    }
}
