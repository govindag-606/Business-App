package com.trading.app.entity

import javax.persistence.*
import java.time.LocalDate
import javax.validation.constraints.*

@Entity
class PaymentHistory {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    @NotNull(message = "Transaction must be associated with payment")
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "transaction_id")
    Transaction transaction

    @NotNull(message = "Payment amount cannot be null")
    @DecimalMin(value = "0.01", message = "Payment amount must be greater than zero")
    BigDecimal amount = 0.0

    @NotNull(message = "Payment date cannot be null")
    @PastOrPresent(message = "Payment date cannot be in the future")
    LocalDate paymentDate

    @NotBlank(message = "Payment mode must be specified")
    @Pattern(regexp = '^(CASH|CHEQUE|ONLINE|BANK_TRANSFER|ADVANCE)$',
             message = 'Payment mode must be CASH, CHEQUE, ONLINE, BANK_TRANSFER, or ADVANCE')
    String paymentMode

    @Size(max = 100, message = "Reference number cannot exceed 100 characters")
    String referenceNumber

    @Size(max = 500, message = "Remarks cannot exceed 500 characters")
    String remarks

    // Cash/bank account this payment moved through. Null only for ADVANCE-mode payments
    // (no real cash moves — advance balance is just reused).
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "account_id")
    Account account

    // Simple toString for debugging
    @Override
    String toString() {
        return "PaymentHistory[id=$id, amount=$amount, date=$paymentDate, mode=$paymentMode]"
    }
}
