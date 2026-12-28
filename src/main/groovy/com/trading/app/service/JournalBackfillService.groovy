package com.trading.app.service

import com.trading.app.entity.party.PartyType
import com.trading.app.entity.account.Account
import com.trading.app.entity.account.AccountCategory
import com.trading.app.entity.ledger.JournalLine
import com.trading.app.entity.ledger.VoucherType
import com.trading.app.repository.AccountRepository
import com.trading.app.repository.AccountTransferRepository
import com.trading.app.repository.AssetRepository
import com.trading.app.repository.CashPaymentRepository
import com.trading.app.repository.ExpenseRepository
import com.trading.app.repository.IncomeRepository
import com.trading.app.repository.JournalEntryRepository
import com.trading.app.repository.JournalLineRepository
import com.trading.app.repository.PartyRepository
import com.trading.app.repository.ProductRepository
import com.trading.app.repository.TransactionRepository
import com.trading.app.entity.ledger.TransactionCategory
import com.trading.app.security.TenantContext
import com.trading.app.entity.Expense
import com.trading.app.entity.ExpenseCategory
import com.trading.app.entity.Income
import com.trading.app.entity.IncomeCategory
import com.trading.app.entity.ledger.PaymentMode
import com.trading.app.entity.ledger.PaymentType
import com.trading.app.entity.ledger.TransactionType
import groovy.transform.PackageScope
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate

import java.time.LocalDate

/**
 * One-time replay of historical rows into the double-entry journal.
 *
 * Phase 1b wired dual-write on every save path. Phase 1c (this) walks the existing
 * rows that pre-date dual-write and reposts them so Phase 2 reports have a complete
 * ledger to read from.
 *
 * Idempotent — every post is keyed on `sourceRef` ("transaction:123", "cashPayment:45",
 * etc.) and skipped if a journal entry with that sourceRef already exists for the tenant.
 * Safe to re-run after dual-write catches up partial data.
 *
 * ponytail: iterates every row in-process (one tenant at a time). For firms with millions
 * of rows, chunk+stream. Today's firms have hundreds, so plain findAll is fine.
 *
 * Also posts a single "Opening Balance Journal" per tenant that captures:
 *   • each Account.openingBalance (CASH/BANK as Dr, LIABILITY as Cr)
 *   • each Party.openingBalance (positive → Dr party-ledger, negative → Cr party-ledger)
 *   • the contra side goes to Capital A/c so the entry balances
 *
 * This is the lazy opening-balance strategy — one journal per tenant dated FY start.
 * Upgrade path if a user has multi-year opening-balance history is to split per FY.
 */
@Service
class JournalBackfillService {

    private static final Logger log = LoggerFactory.getLogger(JournalBackfillService.class)
    private static final String OPENING_BALANCE_SOURCE_REF = "openingBalances"

    @PackageScope final JdbcTemplate jdbc
    @PackageScope final JournalService journalService
    @PackageScope final JournalEntryRepository journalEntryRepository
    @PackageScope final AccountRepository accountRepository
    @PackageScope final PartyRepository partyRepository
    @PackageScope final PartyLedgerAccountService partyLedgerAccountService
    @PackageScope final TransactionRepository transactionRepository
    @PackageScope final CashPaymentRepository cashPaymentRepository
    @PackageScope final ExpenseRepository expenseRepository
    @PackageScope final IncomeRepository incomeRepository
    @PackageScope final AccountTransferRepository accountTransferRepository
    @PackageScope final AssetRepository assetRepository
    @PackageScope final ProductRepository productRepository
    @PackageScope final JournalLineRepository journalLineRepository
    @PackageScope final PlatformTransactionManager txManager
    @PackageScope final JournalPaymentReplayService paymentReplayService

    JournalBackfillService(JdbcTemplate jdbc,
                           JournalService journalService,
                           JournalEntryRepository journalEntryRepository,
                           AccountRepository accountRepository,
                           PartyRepository partyRepository,
                           PartyLedgerAccountService partyLedgerAccountService,
                           TransactionRepository transactionRepository,
                           CashPaymentRepository cashPaymentRepository,
                           ExpenseRepository expenseRepository,
                           IncomeRepository incomeRepository,
                           AccountTransferRepository accountTransferRepository,
                           AssetRepository assetRepository,
                           ProductRepository productRepository,
                           JournalLineRepository journalLineRepository,
                           PlatformTransactionManager txManager,
                           JournalPaymentReplayService paymentReplayService) {
        this.jdbc = jdbc
        this.journalService = journalService
        this.journalEntryRepository = journalEntryRepository
        this.accountRepository = accountRepository
        this.partyRepository = partyRepository
        this.partyLedgerAccountService = partyLedgerAccountService
        this.transactionRepository = transactionRepository
        this.cashPaymentRepository = cashPaymentRepository
        this.expenseRepository = expenseRepository
        this.incomeRepository = incomeRepository
        this.accountTransferRepository = accountTransferRepository
        this.assetRepository = assetRepository
        this.productRepository = productRepository
        this.journalLineRepository = journalLineRepository
        this.txManager = txManager
        this.paymentReplayService = paymentReplayService
    }

    /** Entry point — replay for every FIRM tenant. Returns per-tenant stats. */
    Map<Long, Map> replayAll() {
        Map<Long, Map> results = [:]
        List<Long> firmIds = jdbc.queryForList(
            "SELECT id FROM app_user WHERE role = 'FIRM' AND active = TRUE AND deleted_at IS NULL",
            Long
        )
        firmIds.each { uid ->
            TenantContext.setUserId(uid)
            try {
                // A call on `this` skips the @Transactional proxy, so open the transaction here.
                results[uid] = new TransactionTemplate(txManager).execute { replayForCurrentTenant() }
            } catch (Exception e) {
                log.error("Backfill failed for tenant ${uid}: ${e.message}", e)
                results[uid] = [error: e.message]
            } finally {
                TenantContext.clear()
            }
        }
        return results
    }

    /** Expects TenantContext to already be set to the firm user. */
    @Transactional
    Map replayForCurrentTenant() {
        int accountOpenings = replayAccountOpenings()
        int openingPosted = postOpeningBalanceJournal()
        int openingStocks = replayOpeningStocks()
        int txns          = replayTransactions()
        int inventoryIn   = replayInventoryInForPurchases()
        int advancesApplied = replayAdvanceApplications()
        int payments      = paymentReplayService.replayPayments()
        int cashPmts      = replayCashPayments()
        int expenses      = replayExpenses()
        int incomes       = replayIncome()
        int transfers     = replayAccountTransfers()
        int assets        = replayAssets()
        int partyDrift    = reconcilePartyBalances()
        return [
            accountOpenings       : accountOpenings,
            partyOpenings         : openingPosted,
            openingStocks         : openingStocks,
            transactions          : txns,
            inventoryIn           : inventoryIn,
            advancesApplied       : advancesApplied,
            payments              : payments,
            cashPayments          : cashPmts,
            expenses              : expenses,
            income                : incomes,
            accountTransfers      : transfers,
            assets                : assets,
            partyBalanceDrift     : partyDrift        // count of parties where cached balance != ledger balance
        ]
    }

    // Reconciliation: compare Party.currentBalance (cached, computed from Transaction.dueAmount sums)
    // against the party-ledger account's journal_line sum. Drift > ₹0.01 indicates the dual-system
    // got out of sync — likely a missed journal post or a transaction edit that didn't re-recalc.
    // Reports drift to logs only; does NOT auto-fix (either side could be the wrong one).
    // ponytail: logs the drift; add a scheduled job + /admin/reconcile endpoint if drift becomes routine.
    @PackageScope int reconcilePartyBalances() {
        int drifted = 0
        Account debtors   = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("Debtors (Receivables)")
        Account creditors = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("Creditors (Payables)")
        if (debtors == null || creditors == null) return 0
        partyRepository.findAll().each { p ->
            // Invoice dues plus the party balances that live in the party's own ledger
            // (advanceBalanceAccount): a BUYER's old dues (+), a SUPPLIER's payable (−).
            BigDecimal cached = (p.currentBalance ?: 0.0G) +
                (p.type == PartyType.BUYER    ? (p.advanceGiven ?: 0.0G)    : 0.0G) -
                (p.type == PartyType.SUPPLIER ? (p.advanceReceived ?: 0.0G) : 0.0G)
            def partyLedger = accountRepository.findAll().find { it.partyId == p.id }
            if (partyLedger == null) {
                if (cached.signum() != 0) {
                    log.warn("Party balance drift: party '{}' id={} has cached currentBalance=₹{} but no party-ledger account exists.",
                             p.name, p.id, cached)
                    drifted++
                }
                return
            }
            // Signed Dr−Cr on the party ledger. ASSET natural side (debtor): +ve = they owe us.
            // Normalise so sign matches party.currentBalance (+ve = they owe us).
            BigDecimal signed = journalLineRepository.sumSignedBalance(partyLedger.id,
                java.time.LocalDate.of(1900,1,1), java.time.LocalDate.now()) ?: 0.0G
            // Both debtor-leaf (ASSET parent) and creditor-leaf (LIABILITY parent) use the same sign:
            // Dr − Cr. For a debtor sub-account under ASSET, +ve means they owe us. For a creditor
            // sub-account under LIABILITY, the leaf's category is LIABILITY so Dr − Cr positive would
            // mean "we're owed by this creditor" — unusual but valid. Keep raw signed.
            BigDecimal diff = (cached - signed).abs()
            if (diff.compareTo(new BigDecimal("0.01")) > 0) {
                log.warn("Party balance drift: party '{}' id={} cached=₹{} ledger=₹{} diff=₹{}",
                         p.name, p.id, cached, signed, diff)
                drifted++
            }
        }
        return drifted
    }

    // Account.openingBalance = pre-existing position when the firm started using the app.
    //   CASH/BANK  : Dr Account / Cr Capital                (owner-funded)
    //   LIABILITY  : Dr Opening Balance Equity / Cr Loan    (pre-existing debt, not owner capital)
    // Mirrors AccountService.postOpeningCapitalJournal. Idempotent via accountOpening:${id}.
    private int replayAccountOpenings() {
        int posted = 0
        Account capital       = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("Capital A/c")
        Account openingEquity = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("Opening Balance Equity")
        if (capital == null) return 0
        accountRepository.findAll().each { Account a ->
            BigDecimal opening = a.openingBalance ?: 0.0G
            if (opening.signum() <= 0) return
            if (a.isSystem) return      // chart accounts always open at zero
            def ref = "accountOpening:${a.id}" as String
            if (isAlreadyPosted(ref)) return

            def lines
            String narration
            if (a.type == com.trading.app.entity.account.AccountType.LIABILITY) {
                if (openingEquity == null) return
                lines = [ journalService.debit (openingEquity, opening),
                          journalService.credit(a,             opening) ]
                narration = "Opening balance for ${a.accountHolderName} — pre-existing loan at app start"
            } else {
                lines = [ journalService.debit (a,       opening),
                          journalService.credit(capital, opening) ]
                narration = "Opening balance for ${a.accountHolderName} — owner's capital"
            }
            journalService.post(
                VoucherType.JOURNAL,
                LocalDate.now(),       // historical acquisition date not stored — use today
                narration,
                lines, null, ref, null
            )
            posted++
        }
        return posted
    }

    // ─── Opening Balance Journal ──────────────────────────────────────────────

    private int postOpeningBalanceJournal() {
        if (!journalEntryRepository.findBySourceRef(OPENING_BALANCE_SOURCE_REF).isEmpty()) return 0

        Account capital = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("Capital A/c")
        if (capital == null) return 0

        List<JournalLine> lines = []
        BigDecimal drTotal = 0.0G
        BigDecimal crTotal = 0.0G

        // Account.openingBalance is a numeric field; LedgerReportService.accountBalance
        // adds it directly to the sum of journal lines. Posting it as a journal entry
        // here would double-count. Opening balance belongs on the field, not the ledger.
        // (Party sub-accounts have openingBalance=0 by default, so Party.openingBalance
        // below DOES need a journal line.)

        partyRepository.findAll().each {
            BigDecimal ob = it.openingBalance ?: 0.0G
            if (ob.signum() == 0) return
            def partyLedger = partyLedgerAccountService.getOrCreateForParty(it)
            // +ve = they owe us (debtor); −ve = we owe them (creditor)
            if (ob.signum() > 0) {
                lines << journalService.debit(partyLedger, ob)
                drTotal += ob
            } else {
                lines << journalService.credit(partyLedger, ob.abs())
                crTotal += ob.abs()
            }
        }

        if (lines.isEmpty()) return 0

        // Balancing leg → Capital A/c. Positive balancing figure = owner's equity.
        BigDecimal diff = drTotal - crTotal
        if (diff.signum() > 0)       lines << journalService.credit(capital, diff)
        else if (diff.signum() < 0)  lines << journalService.debit(capital, diff.abs())

        journalService.post(
            VoucherType.JOURNAL,
            LocalDate.now(),       // today — opening-balance journal is a snapshot, no historical date to recover
            "Opening balances (backfilled)",
            lines,
            null,
            OPENING_BALANCE_SOURCE_REF,
            null
        )
        return 1
    }

    // ─── Replay helpers ───────────────────────────────────────────────────────
    //
    // Each helper mirrors the Dr/Cr shape of its Phase 1b dual-write counterpart.
    // All idempotent via `isAlreadyPosted(sourceRef)`.

    private int replayTransactions() {
        int posted = 0
        transactionRepository.findAll().each { tx ->
            def ref = "transaction:${tx.id}" as String
            if (isAlreadyPosted(ref)) return

            def controlName = (tx.type == TransactionType.SALE) ? "Sales" : "Purchases"
            Account control = accountRepository.findFirstByIsSystemTrueAndAccountHolderName(controlName)
            if (control == null) return
            def partyLedger = partyLedgerAccountService.getOrCreateForParty(tx.party)
            BigDecimal amount = tx.amount ?: 0.0G
            if (amount.signum() == 0) return

            // Mirror live posting: tx.amount includes GST for multi-line (per-line gstAmount)
            // or single-line (tx.gstAmount). Split out so Sales/Purchases stays net of tax.
            BigDecimal gstTotal = (tx.lineItems?.size() > 0)
                ? ((tx.lineItems.sum { (it.gstAmount ?: 0.0G) } ?: 0.0G) as BigDecimal)
                : (tx.gstAmount ?: 0.0G)
            BigDecimal netAmount = amount - gstTotal
            Account gstLedger = null
            if (gstTotal.signum() > 0) {
                gstLedger = accountRepository.findFirstByIsSystemTrueAndAccountHolderName(tx.type == TransactionType.SALE ? "GST Output" : "GST Input")
                if (gstLedger == null) {
                    // Chart not seeded → fold GST back into net to keep entry balanced.
                    gstTotal = 0.0G
                    netAmount = amount
                }
            }

            // The initial payment is part of the invoice voucher, like live posting. A row with its own
            // "payment:{id}" voucher is an extra payment with the same remark (same rule as repostInvoiceVoucher).
            def initial = tx.paymentHistory?.find {
                it.remarks == TransactionService.INITIAL_PAYMENT_REMARK && it.account != null && it.amount?.signum() > 0 &&
                    journalEntryRepository.findBySourceRef("payment:${it.id}" as String).isEmpty()
            }
            BigDecimal paid = initial?.amount ?: 0.0G
            BigDecimal remainder = amount - paid

            def lines = []
            if (tx.type == TransactionType.SALE) {
                if (remainder.signum() > 0) lines << journalService.debit(partyLedger, remainder)
                if (paid.signum() > 0)      lines << journalService.debit(initial.account, paid)
                lines << journalService.credit(control,     netAmount)
                if (gstTotal.signum() > 0) lines << journalService.credit(gstLedger, gstTotal)
            } else {
                lines << journalService.debit(control, netAmount)
                if (gstTotal.signum() > 0) lines << journalService.debit(gstLedger, gstTotal)
                if (remainder.signum() > 0) lines << journalService.credit(partyLedger, remainder)
                if (paid.signum() > 0)      lines << journalService.credit(initial.account, paid)
            }
            journalService.post(
                (tx.type == TransactionType.SALE ? VoucherType.SALE : VoucherType.PURCHASE),
                tx.transactionDate.toLocalDate(),
                tx.remarks ?: "${tx.type.name()} — ${tx.party.name}",
                lines,
                tx.invoiceNumber,
                ref,
                tx.financialYear
            )
            posted++
        }
        return posted
    }

    // Same accounts as CashPaymentService.postJournalForCashPayment (PartyLedgerAccountService.
    // advanceBalanceAccount) against the bank/cash account, or Opening Balance Equity for OPENING.
    // Limitation: the live settle-first split (a receipt clearing old dues, a payment refunding an
    // advance) can't be rebuilt from history, so each replayed payment goes to its direction's account.
    private int replayCashPayments() {
        int posted = 0
        Account openingEquity = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("Opening Balance Equity")
        cashPaymentRepository.findAll().each { p ->
            def ref = "cashPayment:${p.id}" as String
            if (isAlreadyPosted(ref)) return
            if (p.party == null) return

            boolean received = p.type == PaymentType.RECEIVED
            boolean opening = p.paymentMode == PaymentMode.OPENING
            Account moneySide = opening ? openingEquity : p.account
            // Same account rule as live posting; the live settle-first split can't be rebuilt from
            // history, so a replayed payment goes wholly to its direction's account.
            Account advanceLedger = partyLedgerAccountService.advanceBalanceAccount(p.party, received)
            if (moneySide == null) return

            List<JournalLine> lines = received
                ? [ journalService.debit (moneySide,     p.amount), journalService.credit(advanceLedger, p.amount) ]
                : [ journalService.debit (advanceLedger, p.amount), journalService.credit(moneySide,     p.amount) ]
            VoucherType vt = opening ? VoucherType.JOURNAL : (received ? VoucherType.RECEIPT : VoucherType.PAYMENT)

            journalService.post(
                vt, p.paymentDate,
                p.description ?: "${p.paymentMode.name()} ${p.type.name().toLowerCase()} — ${p.party.name}",
                lines, null, ref, null
            )
            posted++
        }
        return posted
    }

    // Backfill advance-application journals for historical PaymentHistory(mode=ADVANCE) rows.
    // One ADVANCE payment per transaction is enforced upstream, so sourceRef "advance:${txId}"
    // is unique. Posts Dr/Cr Customer/Supplier Advances vs party-ledger.
    private int replayAdvanceApplications() {
        int posted = 0
        transactionRepository.findAll().each { tx ->
            def advancePmt = tx.paymentHistory?.find { it.paymentMode == PaymentMode.ADVANCE }
            if (advancePmt == null) return
            if (advancePmt.amount == null || advancePmt.amount.signum() <= 0) return
            def ref = "advance:${tx.id}" as String
            if (isAlreadyPosted(ref)) return
            def advanceLedger = partyLedgerAccountService.advanceBalanceAccount(tx.party, tx.type == TransactionType.SALE)
            def partyLedger = partyLedgerAccountService.getOrCreateForParty(tx.party)
            def lines = (tx.type == TransactionType.SALE)
                ? [ journalService.debit (advanceLedger, advancePmt.amount), journalService.credit(partyLedger,   advancePmt.amount) ]
                : [ journalService.debit (partyLedger,  advancePmt.amount),  journalService.credit(advanceLedger, advancePmt.amount) ]
            // Dated when the advance was applied, like live posting (AdvanceService).
            java.time.LocalDate appliedOn = advancePmt.paymentDate ?: tx.transactionDate.toLocalDate()
            journalService.post(
                VoucherType.JOURNAL, appliedOn,
                "Advance applied to ${tx.invoiceNumber ?: ('#' + tx.id)} — ${tx.party.name}",
                lines, null, ref, com.trading.app.util.FinancialYears.labelOf(appliedOn)
            )
            posted++
        }
        return posted
    }

    private int replayExpenses() {
        int posted = 0
        Map<ExpenseCategory, String> map = [
            (ExpenseCategory.TRANSPORT)     : "Transport",
            (ExpenseCategory.RENT)          : "Rent",
            (ExpenseCategory.SALARY)        : "Salary",
            (ExpenseCategory.MISC)          : "Misc Expenses",
            (ExpenseCategory.OWNER_DRAWING) : "Drawings A/c"
        ]
        expenseRepository.findAll().each { Expense e ->
            def ref = "expense:${e.id}" as String
            if (isAlreadyPosted(ref)) return
            if (e.account == null) return
            Account target = accountRepository.findFirstByIsSystemTrueAndAccountHolderName(map[e.category])
            if (target == null) return
            journalService.post(
                VoucherType.PAYMENT, e.expenseDate, e.description ?: e.category.name(),
                [ journalService.debit (target,    e.amount),
                  journalService.credit(e.account, e.amount) ],
                null, ref, e.financialYear
            )
            posted++
        }
        return posted
    }

    private int replayIncome() {
        int posted = 0
        Map<IncomeCategory, String> map = [
            (IncomeCategory.OWNER_CAPITAL) : "Capital A/c",
            (IncomeCategory.BANK_INTEREST) : "Interest Income",
            (IncomeCategory.REFUND)        : "Other Income",
            (IncomeCategory.ASSET_SALE)    : "Other Income",
            (IncomeCategory.MISC)          : "Other Income"
        ]
        incomeRepository.findAll().each { Income i ->
            def ref = "income:${i.id}" as String
            if (isAlreadyPosted(ref)) return
            if (i.account == null) return
            Account source = accountRepository.findFirstByIsSystemTrueAndAccountHolderName(map[i.category])
            if (source == null) return
            journalService.post(
                VoucherType.RECEIPT, i.incomeDate, i.description ?: i.category.name(),
                [ journalService.debit (i.account, i.amount),
                  journalService.credit(source,   i.amount) ],
                null, ref, i.financialYear
            )
            posted++
        }
        return posted
    }

    private int replayAccountTransfers() {
        int posted = 0
        accountTransferRepository.findAll().each { t ->
            def ref = "accountTransfer:${t.id}" as String
            if (isAlreadyPosted(ref)) return
            journalService.post(
                VoucherType.CONTRA, t.transferDate,
                t.description ?: "Transfer: ${t.fromAccount.accountHolderName} → ${t.toAccount.accountHolderName}",
                [ journalService.debit (t.toAccount,   t.amount),
                  journalService.credit(t.fromAccount, t.amount) ],
                null, ref, null
            )
            posted++
        }
        return posted
    }

    // Opening stock on a Product = proprietor contributed inventory. Mirrors
    // InventoryService.postOpeningStockJournal. Idempotent via openingStock:${id}.
    private int replayOpeningStocks() {
        int posted = 0
        Account inventory = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("Inventory")
        Account capital   = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("Capital A/c")
        if (inventory == null || capital == null) return 0
        productRepository.findAll().each { p ->
            BigDecimal qty  = p.openingStock ?: 0.0G
            BigDecimal rate = p.openingStockRate ?: 0.0G
            if (qty.signum() <= 0 || rate.signum() <= 0) return
            BigDecimal value = qty.multiply(rate).setScale(2, BigDecimal.ROUND_HALF_UP)
            if (value.signum() <= 0) return
            def ref = "openingStock:${p.id}" as String
            if (isAlreadyPosted(ref)) return
            journalService.post(
                VoucherType.JOURNAL, LocalDate.now(),
                "Opening stock: ${p.name} × ${qty}",
                [ journalService.debit (inventory, value),
                  journalService.credit(capital,   value) ],
                null, ref, null
            )
            posted++
        }
        return posted
    }

    // Perpetual inventory IN companion for every STOCK PURCHASE transaction.
    // Mirrors TransactionService.postJournalForNewTransaction. Idempotent via inventoryIn:${id}.
    private int replayInventoryInForPurchases() {
        int posted = 0
        Account inventory = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("Inventory")
        Account purchases = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("Purchases")
        if (inventory == null || purchases == null) return 0
        transactionRepository.findAll().each { tx ->
            if (tx.type != TransactionType.PURCHASE) return
            if (tx.transactionCategory != TransactionCategory.STOCK) return
            if (tx.quantity == null || tx.quantity.signum() <= 0) return
            if (tx.rate == null || tx.rate.signum() <= 0) return
            def ref = "inventoryIn:${tx.id}" as String
            if (isAlreadyPosted(ref)) return
            BigDecimal value = tx.quantity.multiply(tx.rate).setScale(2, BigDecimal.ROUND_HALF_UP)
            if (value.signum() <= 0) return
            journalService.post(
                VoucherType.JOURNAL, tx.transactionDate.toLocalDate(),
                "Stock in: ${tx.product?.name ?: 'items'} × ${tx.quantity}",
                [ journalService.debit (inventory, value),
                  journalService.credit(purchases, value) ],
                null, ref, tx.financialYear
            )
            posted++
        }
        return posted
    }

    private int replayAssets() {
        int posted = 0
        Account fixedAssets = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("Fixed Assets")
        Account capital     = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("Capital A/c")
        if (fixedAssets == null || capital == null) return 0
        assetRepository.findAll().each { a ->
            def ref = "asset:${a.id}" as String
            if (isAlreadyPosted(ref)) return
            journalService.post(
                VoucherType.JOURNAL, a.acquiredOn, "Asset acquired: ${a.name}",
                [ journalService.debit (fixedAssets, a.cost),
                  journalService.credit(capital,     a.cost) ],
                null, ref, null
            )
            posted++
        }
        return posted
    }

    // ─── Helpers ──────────────────────────────────────────────────────────────

    private boolean isAlreadyPosted(String sourceRef) {
        !journalEntryRepository.findBySourceRef(sourceRef).isEmpty()
    }

}
