package com.trading.app.service

import groovy.transform.PackageScope
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

import java.math.RoundingMode

/**
 * Counts source rows vs journal entries by sourceRef prefix per tenant.
 *
 * Dual-write errors used to be swallowed; now they propagate (Fix C2). This report
 * is the safety net: if a prior silent-skip left a source row without a journal
 * entry, it shows up here as "source > journal" count difference, so admin can
 * investigate (the backfill replay was removed on 2026-12-30).
 *
 * ponytail: COUNT(*) per source table — not per-row inspection. Spot checks for
 * drift. Full source-to-journal row diff would be the upgrade when a reader
 * complains "I know I posted X but it isn't in Day Book".
 */
@Service
class JournalReconciliationService {

    private static final Logger log = LoggerFactory.getLogger(JournalReconciliationService.class)

    // An edit or delete leaves the old voucher and its reversal side by side; only live vouchers stand for a record.
    private static final String NOT_REVERSED =
        " AND NOT EXISTS (SELECT 1 FROM journal_entry r WHERE r.firm_id = e.firm_id AND r.source_ref = CONCAT('reverse:entry:', e.id))"

    @PackageScope final JdbcTemplate jdbc

    JournalReconciliationService(JdbcTemplate jdbc) {
        this.jdbc = jdbc
    }

    @Transactional(readOnly = true)
    List<Map> report() {
        def rows = []
        List<Long> firmIds = jdbc.queryForList(
            "SELECT id FROM firm WHERE deleted_at IS NULL",
            Long
        )
        firmIds.each { uid ->
            [
                [source: "transaction",   srcQuery: "SELECT COUNT(*) FROM TRANSACTION WHERE cancelled_at IS NULL AND firm_id = ?",       sumQuery: "SELECT COALESCE(SUM(amount), 0) FROM TRANSACTION WHERE firm_id = ?", prefix: "transaction:"],
                [source: "cashPayment",   srcQuery: "SELECT COUNT(*) FROM cash_payment WHERE firm_id = ?",      sumQuery: "SELECT COALESCE(SUM(amount), 0) FROM cash_payment WHERE firm_id = ?", prefix: "cashPayment:"],
                [source: "expense",       srcQuery: "SELECT COUNT(*) FROM expense WHERE firm_id = ?",           sumQuery: "SELECT COALESCE(SUM(amount), 0) FROM expense WHERE firm_id = ?", prefix: "expense:"],
                [source: "income",        srcQuery: "SELECT COUNT(*) FROM income WHERE firm_id = ?",            sumQuery: "SELECT COALESCE(SUM(amount), 0) FROM income WHERE firm_id = ?", prefix: "income:"],
                [source: "accountXfer",   srcQuery: "SELECT COUNT(*) FROM account_transfer WHERE firm_id = ?",  sumQuery: "SELECT COALESCE(SUM(amount), 0) FROM account_transfer WHERE firm_id = ?", prefix: "accountTransfer:"],
                [source: "asset",         srcQuery: "SELECT COUNT(*) FROM asset WHERE firm_id = ?",             sumQuery: "SELECT COALESCE(SUM(cost), 0) FROM asset WHERE firm_id = ?", prefix: "asset:"]
            ].each { def spec ->
                try {
                    int srcCount = jdbc.queryForObject(spec.srcQuery as String, Integer, uid)
                    int jrnCount = jdbc.queryForObject(
                        "SELECT COUNT(DISTINCT source_ref) FROM journal_entry " +
                        "e WHERE firm_id = ? AND source_ref LIKE ?" + NOT_REVERSED,
                        Integer, uid, (spec.prefix as String) + "%"
                    )
                    BigDecimal srcAmount = money(jdbc.queryForObject(spec.sumQuery as String, BigDecimal, uid))
                    BigDecimal jrnAmount = money(jdbc.queryForObject(
                        "SELECT COALESCE(SUM(l.debit), 0) FROM journal_line l " +
                        "JOIN journal_entry e ON l.journal_entry_id = e.id " +
                        "WHERE e.firm_id = ? AND e.source_ref LIKE ?" + NOT_REVERSED,
                        BigDecimal, uid, (spec.prefix as String) + "%"
                    ))
                    rows << [
                        tenantId: uid,
                        source:   spec.source,
                        srcCount: srcCount,
                        jrnCount: jrnCount,
                        gap:      srcCount - jrnCount,
                        srcAmount: srcAmount,
                        jrnAmount: jrnAmount,
                        amountGap: srcAmount - jrnAmount
                    ]
                } catch (Exception e) {
                    log.error("Journal reconciliation failed for tenant {} source {}", uid, spec.source, e)
                    rows << [tenantId: uid, source: spec.source, error: e.message]
                }
            }
        }
        return rows
    }

    private static BigDecimal money(BigDecimal v) {
        (v ?: 0.0G).setScale(2, RoundingMode.HALF_UP)
    }
}
