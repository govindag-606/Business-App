package com.trading.app.service

import com.zaxxer.hikari.HikariDataSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import javax.sql.DataSource
import java.util.concurrent.locks.ReentrantLock

/**
 * Backup / restore for the H2 database using its built-in SCRIPT and RUNSCRIPT commands.
 * SCRIPT writes a single SQL file containing DDL + INSERTs in dependency order (FK-safe).
 * RUNSCRIPT replays it.
 *
 * Restore is safety-netted: before applying the uploaded script, the current DB is dumped
 * to a recovery file; if the import fails halfway, the recovery is replayed so the user
 * is never left with a corrupt or half-loaded DB.
 *
 * All operations serialized through {@link #LOCK} so two simultaneous backups/restores
 * cannot interleave and corrupt each other.
 */
@Service
class DataPortabilityService {

    @Autowired DataSource dataSource

    // JVM-wide lock — ponytail: single-user desktop app, one process = one lock is enough.
    private static final ReentrantLock LOCK = new ReentrantLock()

    /** Snapshot the full DB (DDL + data) as a SQL script. */
    byte[] exportSql() {
        LOCK.lock()
        try {
            File tmp = File.createTempFile("trading-export-", ".sql")
            try {
                runOnFreshConnection { s ->
                    s.execute("SCRIPT TO '${escape(tmp.absolutePath)}'")
                }
                return tmp.readBytes()
            } finally {
                tmp.delete()
            }
        } finally {
            LOCK.unlock()
        }
    }

    /** Replace the entire DB with the contents of the uploaded SQL script.
     *  On failure, the previous state is restored from an auto-snapshot. */
    void importSql(byte[] sql) {
        if (!sql || sql.length == 0) throw new RuntimeException("Empty file — nothing to import.")
        LOCK.lock()
        try {
            File restore  = File.createTempFile("trading-restore-",  ".sql")
            File recovery = File.createTempFile("trading-recovery-", ".sql")
            try {
                restore.bytes = sql
                String restorePath  = escape(restore.absolutePath)
                String recoveryPath = escape(recovery.absolutePath)
                runOnFreshConnection { s ->
                    s.execute("SCRIPT TO '${recoveryPath}'")
                    try {
                        s.execute("DROP ALL OBJECTS")
                        s.execute("RUNSCRIPT FROM '${restorePath}'")
                    } catch (Exception e) {
                        try {
                            s.execute("DROP ALL OBJECTS")
                            s.execute("RUNSCRIPT FROM '${recoveryPath}'")
                        } catch (Exception rollback) {
                            throw new RuntimeException(
                                "Import failed AND rollback failed. DB may be in an inconsistent state. " +
                                "Original error: ${e.message}. Rollback error: ${rollback.message}", e)
                        }
                        throw new RuntimeException("Import failed; previous DB has been restored. Cause: ${e.message}", e)
                    }
                }
                // Recycle every other pooled connection so they re-handshake against the new schema.
                // Without this, the next request that grabs a stale Hikari connection sees
                // "table not found" errors from its cached prepared statements.
                evictPooledConnections()
            } finally {
                restore.delete()
                recovery.delete()
            }
        } finally {
            LOCK.unlock()
        }
    }

    private void runOnFreshConnection(Closure<?> body) {
        dataSource.connection.withCloseable { c ->
            c.createStatement().withCloseable { s ->
                body.call(s)
            }
        }
    }

    private void evictPooledConnections() {
        if (dataSource instanceof HikariDataSource) {
            ((HikariDataSource) dataSource).getHikariPoolMXBean()?.softEvictConnections()
        }
        // Hibernate's @Entity metadata is class-derived (immutable); identity state is
        // restored via H2's "RESTART WITH N" in the dump. Post-restore JPA writes verified
        // by DataPortabilityFKIntegrityTest — no Spring restart needed.
    }

    private static String escape(String path) {
        path.replace("'", "''")
    }
}
