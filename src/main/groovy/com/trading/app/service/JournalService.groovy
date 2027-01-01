package com.trading.app.service

import com.trading.app.entity.account.Account
import com.trading.app.entity.ledger.JournalEntry
import com.trading.app.entity.ledger.JournalLine
import com.trading.app.entity.ledger.VoucherType
import com.trading.app.exception.ValidationException
import com.trading.app.repository.JournalEntryRepository
import com.trading.app.util.FinancialYears
import groovy.transform.PackageScope
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Lazy
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

import java.math.RoundingMode
import java.time.LocalDate

/**
 * Single entry point for posting accounting events.
 *
 * Enforces the double-entry invariants once, here — so no caller has to:
 *   1. ≥ 2 lines
 *   2. Each line has exactly one of (debit > 0) or (credit > 0)
 *   3. SUM(debit) == SUM(credit)  (compared at 2-decimal scale)
 *   4. Every line has a non-null Account
 *
 * All existing writers (TransactionService, PaymentService, CashPaymentService,
 * ExpenseService, IncomeService, AssetService, AccountTransferService) will route
 * their accounting side through this method in Phase 1. Phase 0: nobody calls it
 * yet; the service is wired, the test proves the invariants.
 */
@Service
class JournalService {

    @PackageScope final JournalEntryRepository journalEntryRepository
    @PackageScope final ChartOfAccountsSeeder chartOfAccountsSeeder
    @Autowired @Lazy FinancialYearService financialYearService      // posts through this service itself

    JournalService(JournalEntryRepository journalEntryRepository,
                   ChartOfAccountsSeeder chartOfAccountsSeeder) {
        this.journalEntryRepository = journalEntryRepository
        this.chartOfAccountsSeeder = chartOfAccountsSeeder
    }

    /**
     * Post a balanced journal entry. Lines are attached to a newly-created
     * JournalEntry and persisted atomically via cascade.
     *
     * @param voucherType     SALE / PURCHASE / RECEIPT / PAYMENT / CONTRA / JOURNAL
     * @param entryDate       accounting date (not necessarily today)
     * @param narration       human-readable description (shown in Day Book)
     * @param lines           ≥2 lines, each with account + exactly one of debit/credit > 0
     * @param voucherNumber   optional user-visible number (null → auto-numbered later)
     * @param sourceRef       optional back-ref to originating row (e.g. "transaction:123")
     * @param financialYear   optional FY string ("2026-27") for later filtering
     * @return persisted JournalEntry with all lines attached
     * @throws ValidationException if any invariant fails
     */
    @Transactional
    JournalEntry post(VoucherType voucherType,
                      LocalDate entryDate,
                      String narration,
                      List<JournalLine> lines,
                      String voucherNumber = null,
                      String sourceRef = null,
                      String financialYear = null) {

        // Auto-seed chart for current tenant if missing — covers tests and any firm
        // created before ChartOfAccountsSeeder shipped. Idempotent, cheap when seeded.
        chartOfAccountsSeeder.ensureSeededForCurrentTenant()

        validate(voucherType, entryDate, lines)

        def entry = new JournalEntry(
            voucherType:    voucherType,
            entryDate:      entryDate,
            narration:      narration,
            voucherNumber:  voucherNumber,
            sourceRef:      sourceRef,
            financialYear:  financialYear
        )

        // Set back-pointer on each line so cascade persists them with the parent.
        lines.each { line ->
            line.journalEntry = entry
            // Normalise to 2-decimal scale so later comparisons / sums stay stable.
            line.debit  = (line.debit  ?: 0.0G).setScale(2, RoundingMode.HALF_UP)
            line.credit = (line.credit ?: 0.0G).setScale(2, RoundingMode.HALF_UP)
        }
        entry.lines = lines

        return journalEntryRepository.save(entry)
    }

    // Visible to tests so the Dr=Cr guard can be exercised without persistence.
    @PackageScope
    void validate(VoucherType voucherType, LocalDate entryDate, List<JournalLine> lines) {
        if (voucherType == null)   throw new ValidationException("Voucher type is required.")
        if (entryDate   == null)   throw new ValidationException("Entry date is required.")
        if (lines == null || lines.size() < 2) {
            throw new ValidationException("Journal entry must have at least 2 lines (one debit, one credit).")
        }

        BigDecimal drTotal = 0.0G
        BigDecimal crTotal = 0.0G

        lines.eachWithIndex { line, i ->
            if (line.account == null) {
                throw new ValidationException("Line ${i + 1}: account is required.")
            }
            BigDecimal dr = (line.debit  ?: 0.0G).setScale(2, RoundingMode.HALF_UP)
            BigDecimal cr = (line.credit ?: 0.0G).setScale(2, RoundingMode.HALF_UP)
            if (dr.signum() < 0 || cr.signum() < 0) {
                throw new ValidationException("Line ${i + 1}: debit and credit cannot be negative.")
            }
            boolean hasDr = dr.signum() > 0
            boolean hasCr = cr.signum() > 0
            if (hasDr == hasCr) {
                // either both > 0 (invalid: can't be Dr and Cr on same line)
                // or both == 0 (invalid: empty line)
                throw new ValidationException(
                    "Line ${i + 1} (account '${line.account.accountHolderName}'): " +
                    "must have exactly one of debit or credit > 0."
                )
            }
            drTotal += dr
            crTotal += cr
        }

        if (drTotal.compareTo(crTotal) != 0) {
            throw new ValidationException(
                "Journal entry is unbalanced: debits total ${drTotal}, credits total ${crTotal}. " +
                "Debits and credits must be equal."
            )
        }
    }

    /** Shorthand for the common 2-line case: Dr A, Cr B, same amount. */
    JournalLine debit(Account account, BigDecimal amount, String narration = null) {
        new JournalLine(account: account, debit: amount, credit: 0.0G, narration: narration)
    }

    JournalLine credit(Account account, BigDecimal amount, String narration = null) {
        new JournalLine(account: account, debit: 0.0G, credit: amount, narration: narration)
    }

    /**
     * Delete all JournalEntry rows (and their cascaded lines) that match a sourceRef.
     * Called from every source-row delete (Expense/Income/Asset/Payment/Transaction)
     * so stale journal entries don't survive a user-driven delete.
     *
     * Returns the number of entries removed. Idempotent — zero rows is a no-op.
     */
    @Transactional
    int deleteBySourceRef(String sourceRef) {
        if (!sourceRef) return 0
        def entries = journalEntryRepository.findBySourceRef(sourceRef)
        if (entries.isEmpty()) return 0
        journalEntryRepository.deleteAll(entries)
        return entries.size()
    }

    /**
     * Owner-approved 2026-12-30 (A4/NEW-A/NEW-J/NEW-K): deleting a source row (expense,
     * income, …) must leave an audit trail. Instead of hard-deleting its journal entries,
     * post equal-and-opposite entries dated `reversalDate` (today) with sourceRef
     * `reverse:<original-sourceRef>`. Original entries stay untouched for audit.
     *
     * Returns the number of reversal entries posted.
     */
    @Transactional
    int reverseBySourceRef(String sourceRef, LocalDate reversalDate, String reversalFinancialYear = null) {
        if (!sourceRef) return 0
        def entries = journalEntryRepository.findBySourceRef(sourceRef)
        if (entries.isEmpty()) return 0
        def live = entries.findAll { isLive(it) }
        // FY of the reversal is the FY the reversalDate falls into, not the original's.
        live.each { reverse(it, reversalDate, reversalFinancialYear ?: it.financialYear) }
        return live.size()
    }

    /**
     * Correct the vouchers of an edited record. Owner rule 2026-12-30: when the amount, kind or account changes, the
     * reversal and the new voucher are both dated today, so months already looked at keep their figures.
     * The rule does not name a changed date: the record's own voucher then moves to the new date. Each change does only
     * its own part, so amount and date changed together, or one after the other in any order, leave the same books.
     *
     * @param movedTo the new date when the date was edited, else null
     * @param repost  posts the corrected voucher on the date it receives
     */
    @Transactional
    void correct(String sourceRef, String narration, boolean moneyChanged, LocalDate movedTo, Closure repost) {
        def entries = journalEntryRepository.findBySourceRef(sourceRef).sort { it.id }
        List<String> closedYears = movedTo == null ? [] : financialYearService.getClosedFinancialYears()
        boolean ownFound = false
        if (movedTo != null) entries.eachWithIndex { entry, i ->
            // Until 2027-01-01 a record moved to another year left its first voucher, reversed, in the old one.
            if (closedYears.contains(FinancialYears.labelOf(entry.entryDate))) return
            // A correction stays on the day it was made, which is the day its forerunner was reversed. Corrections made
            // before 2027-01-01 were posted on the record's own date instead, so they move with it.
            if (ownFound && reversalsOf(entries[i - 1]).any { it.entryDate == entry.entryDate }) return
            ownFound = true
            entry.entryDate     = movedTo
            entry.financialYear = FinancialYears.labelOf(movedTo)
            journalEntryRepository.save(entry)
        }
        def live = entries.findAll { isLive(it) }
        if (!moneyChanged) {
            live.each { it.narration = narration; journalEntryRepository.save(it) }
            return
        }
        LocalDate today = LocalDate.now()
        live.each { reverse(it, today, FinancialYears.labelOf(today)) }
        repost.call(today)
    }

    /** A closed year's voucher is never rewritten, so what it stands for must not change or go either. */
    void requireOpenYear(String sourceRef, String what) {
        def closed = journalEntryRepository.findBySourceRef(sourceRef)*.entryDate.collect { FinancialYears.labelOf(it) }
            .find { financialYearService.getClosedFinancialYears().contains(it) }
        if (closed) throw new ValidationException("${what} belongs to closed financial year ${closed} and cannot be changed.")
    }

    // Per-entry marker (not per sourceRef) so a record can be edited any number of times.
    private static String reversalRef(JournalEntry original) { "reverse:entry:${original.id}" as String }

    private List<JournalEntry> reversalsOf(JournalEntry entry) { journalEntryRepository.findBySourceRef(reversalRef(entry)) }

    private boolean isLive(JournalEntry entry) { reversalsOf(entry).isEmpty() }

    private void reverse(JournalEntry original, LocalDate date, String financialYear) {
        def swapped = original.lines.collect { line ->
            new JournalLine(account: line.account, debit: (line.credit ?: 0.0G), credit: (line.debit ?: 0.0G), narration: line.narration)
        }
        post(original.voucherType, date, "Reversal of ${original.narration ?: original.voucherType.name()}",
             swapped, null, reversalRef(original), financialYear)
    }
}
