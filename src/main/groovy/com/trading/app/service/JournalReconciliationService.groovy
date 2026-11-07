package com.trading.app.service

import groovy.transform.PackageScope
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * Counts source rows vs journal entries by sourceRef prefix per tenant.
 *
 * Dual-write errors used to be swallowed; now they propagate (Fix C2). This report
 * is the safety net: if a prior silent-skip left a source row without a journal
 * entry, it shows up here as "source > journal" count difference, so admin can
 * re-run `/admin/accounting/backfill` or investigate.
 *
 * ponytail: COUNT(*) per source table — not per-row inspection. Spot checks for
 * drift. Full source-to-journal row diff would be the upgrade when a reader
 * complains "I know I posted X but it isn't in Day Book".
 */
@Service
class JournalReconciliationService {

    @PackageScope final JdbcTemplate jdbc

    JournalReconciliationService(JdbcTemplate jdbc) {
        this.jdbc = jdbc
    }

    @Transactional(readOnly = true)
    List<Map> report() {
        def rows = []
        List<Long> firmIds = jdbc.queryForList(
            "SELECT id FROM app_user WHERE role = 'FIRM' AND active = TRUE AND deleted_at IS NULL",
            Long
        )
        firmIds.each { uid ->
            [
                [source: "transaction",   srcQuery: "SELECT COUNT(*) FROM TRANSACTION WHERE owner_user_id = ?",       prefix: "transaction:"],
                [source: "cashPayment",   srcQuery: "SELECT COUNT(*) FROM cash_payment WHERE owner_user_id = ?",      prefix: "cashPayment:"],
                [source: "expense",       srcQuery: "SELECT COUNT(*) FROM expense WHERE owner_user_id = ?",           prefix: "expense:"],
                [source: "income",        srcQuery: "SELECT COUNT(*) FROM income WHERE owner_user_id = ?",            prefix: "income:"],
                [source: "accountXfer",   srcQuery: "SELECT COUNT(*) FROM account_transfer WHERE owner_user_id = ?",  prefix: "accountTransfer:"],
                [source: "asset",         srcQuery: "SELECT COUNT(*) FROM asset WHERE owner_user_id = ?",             prefix: "asset:"]
            ].each { def spec ->
                try {
                    int srcCount = jdbc.queryForObject(spec.srcQuery as String, Integer, uid)
                    int jrnCount = jdbc.queryForObject(
                        "SELECT COUNT(DISTINCT source_ref) FROM journal_entry " +
                        "WHERE owner_user_id = ? AND source_ref LIKE ?",
                        Integer, uid, (spec.prefix as String) + "%"
                    )
                    rows << [
                        tenantId: uid,
                        source:   spec.source,
                        srcCount: srcCount,
                        jrnCount: jrnCount,
                        gap:      srcCount - jrnCount
                    ]
                } catch (Exception e) {
                    rows << [tenantId: uid, source: spec.source, error: e.message]
                }
            }
        }
        return rows
    }
}
