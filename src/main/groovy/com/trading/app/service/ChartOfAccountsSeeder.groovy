package com.trading.app.service

import com.trading.app.entity.account.AccountCategory
import groovy.transform.PackageScope
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * Seeds the standard Indian-trader chart of accounts for a firm on first use.
 *
 * Each firm (tenant) gets ~20 system-flagged Account rows that cover every
 * standard voucher mapping used by JournalService. The user never sees most
 * of these in dashboards — they live under Accountant Tools → Chart of Accounts.
 *
 * Idempotent: `seedForUser(id)` is a no-op if that firm already has the system
 * account added last (the sentinel), so a firm seeded earlier gets the new ones. Safe to re-run on every startup
 * and on firm-user creation.
 *
 * Uses JdbcTemplate / native SQL — admin creating a firm user doesn't have
 * TenantContext matching that user's id, so JPA's @TenantId filter would
 * reject the insert. Same pattern as the existing Cash account seed in
 * AdminUserController.
 *
 * ponytail: hard-coded seed list in code, not a DB table. Add a seed table + UI
 * when users ask to customise their chart of accounts beyond "add a bank account".
 */
@Service
class ChartOfAccountsSeeder {

    private static final Logger log = LoggerFactory.getLogger(ChartOfAccountsSeeder.class)

    @PackageScope final JdbcTemplate jdbc

    ChartOfAccountsSeeder(JdbcTemplate jdbc) {
        this.jdbc = jdbc
    }

    /**
     * Standard chart of accounts for an Indian trading firm.
     * (category, type, name) — type=LEDGER means "chart entry, not a bank/cash account".
     * Order matters only for readability in the seed; AccountRepository sorts for UI.
     */
    // Chart-of-accounts rows have no sub-type (type = NULL); category alone classifies them.
    // Format: [category, name].
    static final List<List<Object>> SEEDED_ACCOUNTS = [
        // Asset controls — hold the aggregate; per-party / per-asset sub-accounts get
        // created lazily under them in Phase 1b. GST Input: input tax credit receivable.
        // Supplier Advances: prepayments we've made to suppliers (asset — they owe us goods).
        [AccountCategory.ASSET,     "Debtors (Receivables)"],
        [AccountCategory.ASSET,     "Inventory"],
        [AccountCategory.ASSET,     "Fixed Assets"],
        [AccountCategory.ASSET,     "GST Input"],
        [AccountCategory.ASSET,     "Supplier Advances"],

        // Liability controls. GST Output: tax collected on sales, owed to govt.
        // Customer Advances: prepayments received from customers (liability — we owe them goods).
        [AccountCategory.LIABILITY, "Creditors (Payables)"],
        [AccountCategory.LIABILITY, "Customer Advances"],
        [AccountCategory.LIABILITY, "GST Output"],

        // Equity — proprietor.
        // Opening Balance Equity: contra account for historical pre-app balances (loans
        // already owed, bank/cash balances at app-start). Keeps Capital A/c pure for
        // true owner contributions recorded via OWNER_CAPITAL income.
        [AccountCategory.EQUITY,    "Capital A/c"],
        [AccountCategory.EQUITY,    "Drawings A/c"],
        [AccountCategory.EQUITY,    "Retained Earnings"],
        [AccountCategory.EQUITY,    "Opening Balance Equity"],

        // Income
        [AccountCategory.INCOME,    "Sales"],
        [AccountCategory.INCOME,    "Discount Received"],
        [AccountCategory.INCOME,    "Interest Income"],
        [AccountCategory.INCOME,    "Other Income"],
        [AccountCategory.INCOME,    "Gain on Sale of Assets"],

        // Expense — Cost of Goods Sold separate from Purchases so perpetual COGS doesn't
        // double-count against the Purchases ledger.
        [AccountCategory.EXPENSE,   "Purchases"],
        [AccountCategory.EXPENSE,   "Cost of Goods Sold"],
        [AccountCategory.EXPENSE,   "Rent"],
        [AccountCategory.EXPENSE,   "Salary"],
        [AccountCategory.EXPENSE,   "Transport"],
        [AccountCategory.EXPENSE,   "Depreciation"],
        [AccountCategory.EXPENSE,   "Interest Paid"],
        [AccountCategory.EXPENSE,   "Discount Given"],
        [AccountCategory.EXPENSE,   "Misc Expenses"],
        [AccountCategory.EXPENSE,   "Loss on Sale of Assets"],
        // Paise by which a sale was rounded to whole rupees; either side.
        [AccountCategory.EXPENSE,   "Round Off"]
    ]

    private static final String SENTINEL_NAME = SEEDED_ACCOUNTS.last()[1]

    /** Seed for the current tenant if not already seeded. Called from dual-write entry
     *  points so chart accounts are guaranteed present at post time — covers tests and
     *  any firm that was onboarded before this feature shipped. */
    int ensureSeededForCurrentTenant() {
        Long uid = com.trading.app.security.TenantContext.getUserId()
        if (uid == null || uid == -1L) return 0
        return seedForUser(uid)
    }

    /**
     * Idempotent seed. Returns the number of rows inserted (0 if already seeded).
     */
    @Transactional
    int seedForUser(Long firmId) {
        if (firmId == null) throw new IllegalArgumentException("firmId is required")

        int existing = jdbc.queryForObject(
            "SELECT COUNT(*) FROM account WHERE firm_id = ? AND is_system = TRUE AND name = ?",
            Integer, firmId, SENTINEL_NAME
        )
        if (existing > 0) {
            return 0
        }

        Date now = new Date()
        int inserted = 0
        SEEDED_ACCOUNTS.each { row ->
            AccountCategory category = (AccountCategory) row[0]
            String          name     = (String)          row[1]

            // Only system rows count: postings look for those, so a bank account the firm itself
            // named "Rent" or "Round Off" cannot stand in for one.
            int already = jdbc.queryForObject(
                "SELECT COUNT(*) FROM account WHERE firm_id = ? AND is_system = TRUE AND name = ?",
                Integer, firmId, name
            )
            if (already > 0) return

            // type = NULL for chart-of-accounts rows (not a user-pickable bank/cash/loan).
            jdbc.update(
                "INSERT INTO account " +
                "(firm_id, name, type, category, is_system, opening_balance, active, " +
                " date_created, last_updated, version) " +
                "VALUES (?, ?, NULL, ?, TRUE, 0, TRUE, ?, ?, 0)",
                firmId, name, category.name(), now, now
            )
            inserted++
        }
        log.info("Seeded {} chart-of-accounts rows for user {}", inserted, firmId)
        return inserted
    }

    /**
     * Seed every existing firm — called from StartupSeed on boot so that
     * firms created before this feature shipped are upgraded automatically.
     */
    @Transactional
    void seedForAllFirmUsers() {
        try {
            List<Long> firmIds = jdbc.queryForList(
                "SELECT id FROM firm WHERE deleted_at IS NULL",
                Long
            )
            firmIds.each { seedForUser(it) }
        } catch (Exception e) {
            // Table may not exist on a fresh DB where Hibernate hasn't run DDL yet.
            // Next startup will catch it.
            log.warn("Chart-of-accounts bulk seed skipped: {}", e.message)
        }
    }
}
