package com.trading.app.util
import com.trading.app.exception.ValidationException

import com.trading.app.entity.Party
import com.trading.app.entity.Product
import com.trading.app.entity.TransactionType
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component

@Component
class TransactionValidator {

    @Autowired AdvanceBalanceCalculator advanceBalanceCalculator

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
