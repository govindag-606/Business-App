package com.trading.app.service

import com.trading.app.entity.ReconciliationStatus
import com.trading.app.entity.account.Account
import com.trading.app.entity.account.AccountType
import com.trading.app.entity.ledger.BankStatementLine
import com.trading.app.exception.ValidationException
import com.trading.app.repository.AccountRepository
import com.trading.app.repository.BankStatementLineRepository
import com.trading.app.repository.JournalLineRepository
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

/**
 * Compares a bank statement with the books of that bank account, both ways. The books are the vouchers of the account, so
 * bill payments, expenses, transfers, loans and all else are found alike. Nothing here changes the books.
 */
@Service
class ReconciliationService {

    private static final int DAYS = 3            // between the day in the books and the day at the bank
    private static final int DAYS_BY_HAND = 90   // a cheque may take its time; such an entry is only offered
    private static final int MOST_WITH_CHOICES = 200      // open lines that get entries to pick from, so that the page stays quick

    @Autowired BankStatementLineRepository lineRepository
    @Autowired JournalLineRepository journalLineRepository
    @Autowired AccountRepository accountRepository
    @Autowired BankStatementParser parser

    List<Account> bankAccounts() { accountRepository.findByTypeAndActiveTrueOrderByAccountHolderNameAsc(AccountType.BANK) }

    /** Keeps the lines of a file. A line that is here already is not kept twice, so months may overlap. */
    @Transactional
    Map<String, Object> read(Long accountId, String csv) {
        Account account = accountId == null ? null : accountRepository.findByIdForUpdate(accountId).orElse(null)      // the same file sent twice at once
        if (account?.type != AccountType.BANK) throw new ValidationException("Pick the bank account of this statement.")
        Map<String, List> file = parser.parse(csv)
        Map<List, List<BankStatementLine>> here = linesOf(accountId).groupBy { [it.bankDate, it.amount] }
        LocalDateTime now = LocalDateTime.now()
        int added = 0
        file.lines.each { BankStatementRecord r ->
            List<BankStatementLine> alike = here[[r.date, r.amount]]
            BankStatementLine known = alike?.find { it.description == null || it.description == r.description && it.moneyIn == r.moneyIn }
            if (known != null) {
                alike.removeElement(known)
                if (known.description == null) { known.description = r.description; known.moneyIn = r.moneyIn }      // kept before 2027-01-02, without its text
                return
            }
            lineRepository.save(new BankStatementLine(account: account, bankDate: r.date, description: r.description, amount: r.amount, moneyIn: r.moneyIn, createdBy: "SYSTEM", createdAt: now))
            added++
        }
        return [added: added, known: file.lines.size() - added, leftOut: file.leftOut] as Map<String, Object>
    }

    /** Takes out the lines of the last file, for one that was read into the wrong account. */
    @Transactional
    int removeLastFile(Long accountId) {
        List<BankStatementLine> lines = linesOf(accountId)
        LocalDateTime last = lines*.createdAt.findAll().max()
        List<BankStatementLine> gone = lines.findAll { it.createdAt == last }
        lineRepository.deleteAll(gone)
        return gone.size()
    }

    /**
     * both: [line, entries] found on both sides; bankOnly: [line, choices, parts] with the entries it could be and the smaller
     * ones it could be together; booksOnly: entries the bank does not show on the days of a statement; between: how many lie on
     * days between two files, where nobody knows; aside: lines set aside.
     */
    @Transactional(readOnly = true)
    Map<String, Object> overview(Long accountId) {
        List<BankStatementLine> lines = linesOf(accountId)
        List<Map> entries = entriesOf(accountId)
        Map<BigDecimal, List<Map>> byAmount = entries.groupBy { it.amount.abs() }
        Map<BankStatementLine, List<Map>> found = new IdentityHashMap<>()
        Closure take = { BankStatementLine line, List<Map> some -> some.each { it.taken = true }; found[line] = some }
        Closure pair = { List<BankStatementLine> some, Closure<Boolean> also -> some.each { line ->
            Map entry = byAmount[line.amount]?.find { !it.taken && sameWay(line, it) && also(line, it) }
            if (entry) take(line, [entry])
        } }
        lines.findAll { it.status == ReconciliationStatus.MATCHED && it.matchedRef }.each { line ->
            List<Map> picked = line.matchedRef.split(",").collect { String ref -> entries.find { !it.taken && it.ref == ref && sameWay(line, it) } }
            if (picked.every() && comesTo(line, picked)) take(line, picked)
        }
        List<BankStatementLine> open = lines.findAll { it.status != ReconciliationStatus.UNMATCHED && !found[it] }
        // The same day first. Then the earliest entry near enough: taken in order of days this leaves the fewest lines open.
        pair(open) { line, entry -> entry.date == line.bankDate }
        pair(open.findAll { !found[it] }) { line, entry -> apart(line, entry) <= DAYS }
        // One payment for several bills, or for a bill with several lines: all entries of one party on one day.
        List<BankStatementLine> left = open.findAll { !found[it] }
        if (left) {
            Closure party = partyOf()
            List<List<Map>> together = entries.findAll { !it.taken && party(it) }.groupBy { [party(it), it.date, it.amount > 0] }.values().findAll { it.size() > 1 }
            left.each { line ->
                List<Map> some = together.find { !it.any { e -> e.taken } && sameWay(line, it[0]) && apart(line, it[0]) <= DAYS && comesTo(line, it) }
                if (some) take(line, some)
            }
        }

        int asked = 0
        Closure withChoices = { BankStatementLine line ->
            if (++asked > MOST_WITH_CHOICES) return [line: line, choices: [], parts: []]
            List<Map> near = entries.findAll { !it.taken && it.ref && it.amount.abs() <= line.amount && sameWay(line, it) && apart(line, it) <= DAYS_BY_HAND }.sort { apart(line, it) }
            [line: line, choices: near.findAll { it.amount.abs() == line.amount }.take(8), parts: near.findAll { it.amount.abs() < line.amount }.take(20).with { it.size() > 1 ? it : [] }]
        }
        List<List<LocalDate>> periods = periodsOf(lines)
        LocalDate from = lines ? lines.first().bankDate : null, to = lines ? lines.last().bankDate : null
        Closure covered = { LocalDate day -> periods.any { !day.isBefore(it[0]) && !day.isAfter(it[1]) } }
        List<Map> alone = entries.findAll { !it.taken && from && !it.date.isBefore(from) && !it.date.isAfter(to) }
        List<Map> bankOnly = open.findAll { !found[it] }.collect(withChoices)
        List<Map> aside = lines.findAll { it.status == ReconciliationStatus.UNMATCHED }.collect(withChoices)
        return [periods: periods, to: to, lastFile: lines*.createdAt.findAll().max(),
                balance: to ? journalLineRepository.sumSignedBalance(accountId, LocalDate.of(1900, 1, 1), to) : null,
                both: lines.findAll { found[it] }.collect { [line: it, entries: found[it]] },
                bankOnly: bankOnly,
                booksOnly: alone.findAll { covered(it.date) }, between: alone.count { !covered(it.date) },
                aside: aside,
                // so the page can say only the first MOST_WITH_CHOICES open lines were given entries to pick from (NEW50)
                choiceCap: MOST_WITH_CHOICES, choicesCapped: asked > MOST_WITH_CHOICES] as Map<String, Object>
    }

    /** The owner says which entry this line is, or which ones it is together. */
    @Transactional
    void match(Long lineId, List<String> refs) {
        BankStatementLine line = lineOf(lineId)
        Map view = overview(line.account?.id)
        Map row = (view.bankOnly + view.aside).find { it.line.id == line.id }
        List<Map> offered = (row?.choices ?: []) + (row?.parts ?: []), picked = refs.findAll().unique().collect { String ref -> offered.find { it.ref == ref } }
        if (!picked || !picked.every()) throw new ValidationException("This entry does not fit the line: it has another amount, or another line of the statement has it already.")
        if (!comesTo(line, picked)) throw new ValidationException("The ticked entries come to ₹${picked.sum { it.amount }.abs()}, the line of the bank is ₹${line.amount}.")
        decide(line, ReconciliationStatus.MATCHED, picked*.ref.join(","), null)
    }

    /** Not to be looked for any more, e.g. one that was found wrongly. */
    @Transactional
    void setAside(Long lineId, String reason) { decide(lineOf(lineId), ReconciliationStatus.UNMATCHED, null, reason?.trim()?.take(500) ?: null) }

    /** Looked for again. */
    @Transactional
    void reopen(Long lineId) { decide(lineOf(lineId), ReconciliationStatus.PENDING, null, null) }

    private void decide(BankStatementLine line, ReconciliationStatus status, String ref, String notes) {
        line.status = status
        line.matchedRef = ref
        line.notes = notes
        line.decidedAt = LocalDateTime.now()
        lineRepository.save(line)
    }

    private BankStatementLine lineOf(Long id) { lineRepository.findById(id).orElseThrow { new ValidationException("This line of the statement does not exist any more.") } }

    private List<BankStatementLine> linesOf(Long accountId) { lineRepository.findByAccountIdOrderByBankDateAscIdAsc(accountId).toList() }

    private List<Map> entriesOf(Long accountId) {
        journalLineRepository.findLiveMoves(accountId).collect { Object[] r -> [ref: r[0], text: r[1], amount: r[2], date: r[3], taken: false] as Map }.sort { it.date }
    }

    /** The party of an entry, null when it has none. */
    private Closure partyOf() {
        Map<String, Map<Long, Long>> ids = [transaction: lineRepository.partiesOfBills(), payment: lineRepository.partiesOfPayments(), cashPayment: lineRepository.partiesOfReceipts()].collectEntries { kind, rows ->
            [kind, rows.collectEntries { Object[] row -> [row[0], row[1]] }]
        }
        return { Map entry -> List<String> ref = (entry.ref ?: "").split(":") as List; ref.size() == 2 && ref[1].isLong() ? ids[ref[0]]?.get(ref[1] as Long) : null }
    }

    /** First and last day of each file; files that follow each other within a week count as one. */
    private static List<List<LocalDate>> periodsOf(List<BankStatementLine> lines) {
        List<List<LocalDate>> periods = []
        lines.groupBy { it.createdAt }.values().collect { [it*.bankDate.min(), it*.bankDate.max()] }.sort { it[0] }.each { period ->
            if (periods && ChronoUnit.DAYS.between(periods[-1][1], period[0]) <= 7) periods[-1][1] = [periods[-1][1], period[1]].max()
            else periods << period
        }
        return periods
    }

    private static boolean sameWay(BankStatementLine line, Map entry) { line.moneyIn == null || line.moneyIn == (entry.amount > 0) }

    private static boolean comesTo(BankStatementLine line, List<Map> entries) { entries.sum { it.amount }.abs() == line.amount }

    private static long apart(BankStatementLine line, Map entry) { Math.abs(ChronoUnit.DAYS.between(line.bankDate, entry.date as LocalDate)) }
}
