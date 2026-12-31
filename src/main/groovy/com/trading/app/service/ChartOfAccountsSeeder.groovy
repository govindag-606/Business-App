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
 * Idempotent: `seedForUser(id)` is a no-op if that firm already has a system
 * account named "Capital A/c" (the sentinel). Safe to re-run on every startup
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

        // Equity — proprietor (Capital A/c is the sentinel for idempotency).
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
        [AccountCategory.EXPENSE,   "Loss on Sale of Assets"]
    ]

    private static final String SENTINEL_NAME = "Capital A/c"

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
    int seedForUser(Long ownerUserId) {
        if (ownerUserId == null) throw new IllegalArgumentException("ownerUserId is required")

        int existing = jdbc.queryForObject(
            "SELECT COUNT(*) FROM account WHERE owner_user_id = ? AND is_system = TRUE AND name = ?",
            Integer, ownerUserId, SENTINEL_NAME
        )
        if (existing > 0) {
            return 0
        }

        Date now = new Date()
        int inserted = 0
        SEEDED_ACCOUNTS.each { row ->
            AccountCategory category = (AccountCategory) row[0]
            String          name     = (String)          row[1]

            // Skip rows that happen to already exist (admin may have added a
            // user-created account with the same name before upgrade).
            int already = jdbc.queryForObject(
                "SELECT COUNT(*) FROM account WHERE owner_user_id = ? AND name = ?",
                Integer, ownerUserId, name
            )
            if (already > 0) return

            // type = NULL for chart-of-accounts rows (not a user-pickable bank/cash/loan).
            jdbc.update(
                "INSERT INTO account " +
                "(owner_user_id, name, type, category, is_system, opening_balance, active, " +
                " date_created, last_updated, version) " +
                "VALUES (?, ?, NULL, ?, TRUE, 0, TRUE, ?, ?, 0)",
                ownerUserId, name, category.name(), now, now
            )
            inserted++
        }
        log.info("Seeded {} chart-of-accounts rows for user {}", inserted, ownerUserId)
        return inserted
    }

    /**
     * Seed every existing FIRM user — called from StartupSeed on boot so that
     * firms created before this feature shipped are upgraded automatically.
     */
    @Transactional
    void seedForAllFirmUsers() {
        try {
            List<Long> firmUserIds = jdbc.queryForList(
                "SELECT id FROM app_user WHERE role = 'FIRM_ADMIN' AND parent_firm_user_id IS NULL AND active = TRUE AND deleted_at IS NULL",
                Long
            )
            firmUserIds.each { seedForUser(it) }
        } catch (Exception e) {
            // Table may not exist on a fresh DB where Hibernate hasn't run DDL yet.
            // Next startup will catch it.
            log.warn("Chart-of-accounts bulk seed skipped: {}", e.message)
        }
    }
}
