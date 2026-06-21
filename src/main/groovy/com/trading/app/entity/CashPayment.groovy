package com.trading.app.entity

import groovy.transform.ToString
import javax.persistence.*
import javax.persistence.Version
import java.time.LocalDate
import javax.validation.constraints.*

@Entity
@ToString(includeNames = true)
class CashPayment {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    @NotNull(message = "Party must be associated with cash payment")
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "party_id")
    Party party

    @NotNull(message = "Payment date cannot be null")
    @PastOrPresent(message = "Payment date cannot be in the future")
    LocalDate paymentDate = LocalDate.now()

    @NotNull(message = "Payment amount cannot be null")
    @DecimalMin(value = "0.01", message = "Payment amount must be greater than zero")
    BigDecimal amount = 0.0

    @NotBlank(message = "Description cannot be empty")
    @Size(max = 500, message = "Description cannot exceed 500 characters")
    String description

    @NotBlank(message = "Payment mode must be specified")
    @Pattern(regexp = '^(CASH|CHEQUE|ONLINE|BANK_TRANSFER)$', message = 'Payment mode must be CASH, CHEQUE, ONLINE, or BANK_TRANSFER')
    String paymentMode = "CASH"

    @NotNull(message = "Payment type must be specified")
    @Enumerated(EnumType.STRING)
    PaymentType type // RECEIVED, PAID

    @Size(max = 100, message = "Reference number cannot exceed 100 characters")
    String referenceNumber

    @Size(max = 500, message = "Remarks cannot exceed 500 characters")
    String remarks

    // Which cash/bank account this payment went into or came from.
    // Nullable — existing payments without account tracking are unaffected.
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "account_id")
    Account account

    @Version Long version = 0L
    Date dateCreated = new Date()
}

enum PaymentType {
    RECEIVED, // When buyer pays us for credit
    PAID      // When we pay supplier for credit
}