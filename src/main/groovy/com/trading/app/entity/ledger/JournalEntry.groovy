package com.trading.app.entity.ledger

import groovy.transform.ToString
import jakarta.persistence.*
import jakarta.validation.constraints.*
import org.hibernate.annotations.TenantId
import org.springframework.format.annotation.DateTimeFormat

import java.time.LocalDate

/**
 * A single accounting event. One voucher = one JournalEntry = ≥2 JournalLines
 * whose SUM(Dr) == SUM(Cr). The Dr=Cr invariant is enforced in JournalService.post().
 *
 * Written by the voucher-building writers (TransactionService, PaymentService, …)
 * alongside their user-facing row. Read by all reports (Balance Sheet, P&L,
 * Trial Balance, Day Book, Ledger) — these become SQL formulas over journal_line.
 */
@Entity
@ToString(includeNames = true)
@Table(name = "journal_entry",
       indexes = [
           @Index(name = "ix_journal_entry_owner_date", columnList = "owner_user_id, entry_date"),
           @Index(name = "ix_journal_entry_fy", columnList = "owner_user_id, financial_year")
       ])
class JournalEntry {

    @TenantId
    @Column(name = "owner_user_id")
    Long ownerUserId

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    @NotNull
    @Column(name = "entry_date", nullable = false)
    LocalDate entryDate

    @NotNull
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    VoucherType voucherType

    // User-visible number: e.g. "S/2026-27/042", "R/2026-27/001".
    @Size(max = 50)
    @Column(name = "voucher_number", length = 50)
    String voucherNumber

    @Size(max = 500)
    @Column(length = 500)
    String narration

    // Back-reference to the originating row (polymorphic: Transaction, CashPayment,
    // Expense, Income, Asset, AccountTransfer). Convention: "transaction:123",
    // "cashPayment:45" — kept as a string to avoid a switch of real FKs across tables.
    @Size(max = 60)
    @Column(name = "source_ref", length = 60)
    String sourceRef

    @Size(max = 10)
    @Column(name = "financial_year", length = 10)
    String financialYear

    // Non-null = FY closed, this entry is immutable.
    @Column(name = "closed_at")
    @Temporal(TemporalType.TIMESTAMP)
    Date closedAt

    @OneToMany(mappedBy = "journalEntry", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    @OrderColumn(name = "line_order")
    List<JournalLine> lines = []

    @Version Long version = 0L

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    @Temporal(TemporalType.TIMESTAMP)
    @Column(name = "created_at", updatable = false)
    Date createdAt = new Date()

    @Column(name = "created_by")
    Long createdBy       // user id who posted this entry (nullable for system seeders)

    @PrePersist
    void onPersist() {
        this.createdAt = this.createdAt ?: new Date()
    }
}
