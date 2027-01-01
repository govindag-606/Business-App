package com.trading.app.entity.ledger

import com.trading.app.entity.account.Account
import groovy.transform.ToString
import jakarta.persistence.*
import jakarta.validation.constraints.*
import org.hibernate.annotations.TenantId

/**
 * One side of a journal entry — either a debit OR a credit on a single Account.
 *
 * Exactly one of (debit, credit) must be > 0; the other must be 0.
 * This per-line constraint and the Dr=Cr-sum constraint are both enforced in
 * JournalService.post(). The DB CHECK is a belt-and-suspenders safety net.
 */
@Entity
@ToString(includeNames = true, excludes = "journalEntry")   // the entry prints its lines
@Table(name = "journal_line",
       indexes = [
           @Index(name = "ix_journal_line_account", columnList = "account_id"),
           @Index(name = "ix_journal_line_entry",   columnList = "journal_entry_id")
       ])
class JournalLine {

    @TenantId
    @Column(name = "firm_id")
    Long firmId

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "journal_entry_id", nullable = false)
    JournalEntry journalEntry

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "account_id", nullable = false)
    Account account

    @NotNull
    @DecimalMin(value = "0", message = "Debit cannot be negative")
    @Column(nullable = false, precision = 15, scale = 2)
    BigDecimal debit = 0.0G

    @NotNull
    @DecimalMin(value = "0", message = "Credit cannot be negative")
    @Column(nullable = false, precision = 15, scale = 2)
    BigDecimal credit = 0.0G

    @Size(max = 300)
    @Column(length = 300)
    String narration
}
