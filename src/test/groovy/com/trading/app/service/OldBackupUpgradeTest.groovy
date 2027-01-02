package com.trading.app.service

import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

import java.sql.DriverManager
import java.sql.Statement

import static org.junit.jupiter.api.Assertions.assertEquals

/** A full backup from before the firm table: every owner's login becomes a firm, staff and records follow. One firm's backup: SC-20. */
class OldBackupUpgradeTest {

    /** Version 16: a statement line belongs to a bank account and names its voucher, no longer a bill and a payment. */
    @Test
    void statementLinesMoveToTheirBankAccount() {
        String url = "jdbc:h2:mem:lines-${UUID.randomUUID()}"
        def flyway = { String target -> Flyway.configure().dataSource(url, 'sa', '').locations('classpath:db/migration').target(target).load() }
        DriverManager.getConnection(url, 'sa', '').withCloseable { conn -> conn.createStatement().withCloseable { Statement s ->
            flyway('15').migrate()
            s.execute("INSERT INTO firm (id, name, date_created, last_updated) VALUES (1, 'One bank', LOCALTIMESTAMP, LOCALTIMESTAMP), (2, 'Two banks', LOCALTIMESTAMP, LOCALTIMESTAMP)")
            s.execute("INSERT INTO party (id, firm_id, name, category, type) VALUES (1, 1, 'Buyer', 'INDIVIDUAL', 'BUYER'), (2, 2, 'Buyer', 'INDIVIDUAL', 'BUYER')")
            s.execute("INSERT INTO account (id, firm_id, name, type, opening_balance) VALUES (1, 1, 'SBI', 'BANK', 0), (2, 2, 'HDFC', 'BANK', 0), (3, 2, 'ICICI', 'BANK', 0), (4, 2, 'Cash', 'CASH', 0)")
            s.execute("INSERT INTO transaction (id, firm_id, party_id, amount, transaction_date, transaction_category, type, customer_name) SELECT x, CASE WHEN x = 1 THEN 1 ELSE 2 END, CASE WHEN x = 1 THEN 1 ELSE 2 END, 100, LOCALTIMESTAMP, 'GST_BILL', 'SALE', '' FROM SYSTEM_RANGE(1, 3)")
            s.execute("INSERT INTO payment_history (id, firm_id, transaction_id, account_id, amount, payment_date, payment_mode) VALUES (7, 2, 2, 3, 100, CURRENT_DATE, 'ONLINE'), (8, 2, 2, 3, 40, CURRENT_DATE, 'ONLINE'), (9, 2, 3, 4, 30, CURRENT_DATE, 'CASH')")
            s.execute("INSERT INTO journal_entry (firm_id, entry_date, voucher_type, source_ref) VALUES (2, CURRENT_DATE, 'RECEIPT', 'payment:8')")
            s.execute("""INSERT INTO transaction_reconciliation (id, firm_id, transaction_id, matched_payment_id, bank_statement_amount, bank_statement_date, status) VALUES
                (1, 1, 1, NULL, 100, CURRENT_DATE, 'PENDING'), (2, 2, 2, 7, 100, CURRENT_DATE, 'MATCHED'), (3, 2, 2, 8, 40, CURRENT_DATE, 'MATCHED'),
                (4, 2, 2, NULL, 100, CURRENT_DATE, 'AMBIGUOUS'), (5, 2, 3, NULL, 100, CURRENT_DATE, 'MANUAL_OVERRIDE'), (6, 2, 3, 9, 30, CURRENT_DATE, 'MATCHED')""")
            s.execute('ALTER TABLE transaction_reconciliation RENAME CONSTRAINT FKa4iyr9jlpcnp8nbxte5c6wyhb TO named_by_an_older_version')
            flyway('16').migrate()
            def rows = []; s.executeQuery("SELECT id || ' ' || status || ' ' || COALESCE(CAST(account_id AS VARCHAR), '-') || ' ' || COALESCE(matched_ref, '-') FROM transaction_reconciliation ORDER BY id").withCloseable { rs -> while (rs.next()) rows << rs.getString(1) }
            assertEquals(['1 PENDING 1 -', '2 MATCHED 3 transaction:2', '3 MATCHED 3 payment:8', '4 PENDING 3 -', '5 UNMATCHED - -', '6 MATCHED - transaction:3'], rows)
        } }
    }

    @ParameterizedTest
    @ValueSource(strings = ['7', '9'])
    void everyOwnerBecomesAFirm(String version) {
        String url = "jdbc:h2:mem:old-${UUID.randomUUID()}"
        def flyway = { String target ->
            def config = Flyway.configure().dataSource(url, 'sa', '').locations('classpath:db/migration')
            if (target) config.target(target)
            config.load()
        }
        DriverManager.getConnection(url, 'sa', '').withCloseable { conn -> conn.createStatement().withCloseable { Statement s ->
            flyway(version).migrate()
            boolean staff = version == '9'      // staff came with version 8
            String owner = staff ? 'FIRM_ADMIN' : 'FIRM'
            s.execute("INSERT INTO app_user (id, username, password_hash, role, firm_name) VALUES (1, 'admin', '-', 'ADMIN', NULL), (2, 'ramesh', '-', '${owner}', 'Ramesh Traders'), (4, 'sita', '-', '${owner}', ' ')")
            if (staff) s.execute("INSERT INTO app_user (id, username, password_hash, role, parent_firm_user_id) VALUES (3, 'helper', '-', 'FIRM_EDITOR', 2)")
            s.execute("INSERT INTO party (owner_user_id, name, category, type) VALUES (2, 'Buyer', 'INDIVIDUAL', 'BUYER'), (4, 'Buyer', 'INDIVIDUAL', 'BUYER'), (-1, 'Owner', 'INDIVIDUAL', 'PROPRIETOR')")
            s.execute("INSERT INTO firm_settings (owner_user_id, overdue_threshold_days) VALUES (-1, 30), (2, 30)")

            new BackupVersionService(flyway(null)).upgradeRestored(s)

            def rows = { String sql -> def out = []; s.executeQuery(sql).withCloseable { rs -> while (rs.next()) out << rs.getString(1) }; out }
            assertEquals(['2 Ramesh Traders', '4 sita'], rows("SELECT id || ' ' || name FROM firm ORDER BY id"))
            assertEquals(['admin -', 'ramesh 2'] + (staff ? ['helper 2'] : []) + ['sita 4'], rows("SELECT username || ' ' || COALESCE(CAST(firm_id AS VARCHAR), '-') FROM app_user ORDER BY id"))
            assertEquals(['2', '4'], rows("SELECT firm_id FROM party WHERE name = 'Buyer' ORDER BY id"))
            assertEquals(['2'], rows('SELECT firm_id FROM firm_settings'))
            s.execute("INSERT INTO firm (name, date_created, last_updated) VALUES ('Next', LOCALTIMESTAMP, LOCALTIMESTAMP)")
            assertEquals(['5'], rows("SELECT id FROM firm WHERE name = 'Next'"))
        } }
    }
}
