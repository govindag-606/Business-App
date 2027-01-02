package com.trading.app.entity.ledger

import com.trading.app.entity.ReconciliationStatus
import com.trading.app.entity.account.Account
import jakarta.persistence.*
import org.hibernate.annotations.TenantId
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * One line of a bank statement. Whether the books have it too is worked out each time (ReconciliationService.overview);
 * only what a person decided is kept: MATCHED with the voucher that was picked, UNMATCHED = set aside.
 */
@Entity
@Table(name = "transaction_reconciliation", indexes = [
    @Index(name = "idx_status", columnList = "status")
])
class BankStatementLine {

    @TenantId
    @Column(name = "firm_id")
    Long firmId

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "account_id")
    Account account

    @Column(name = "bank_statement_date")
    LocalDate bankDate

    @Column(length = 500)
    String description

    /** Always above zero; moneyIn tells the direction, null when the file did not say it. */
    @Column(name = "bank_statement_amount", nullable = false)
    BigDecimal amount = 0.0G

    @Column(name = "money_in")
    Boolean moneyIn

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    ReconciliationStatus status = ReconciliationStatus.PENDING

    /**
     * JournalEntry.sourceRef of the picked vouchers, a comma between them. Not their ids: a corrected record gets a new voucher
     * with the same reference. Only that of a loan entry holds its date and amount; once corrected, its line is open again.
     */
    @Column(name = "matched_ref", length = 1300)
    String matchedRef

    @Column(length = 500)
    String notes

    @Column(name = "reconciliation_date")
    LocalDateTime decidedAt

    @Column(name = "created_by")
    String createdBy

    /** The same for all lines of one file, so that the last file can be taken out again. */
    @Column(name = "created_at", updatable = false)
    LocalDateTime createdAt
}
