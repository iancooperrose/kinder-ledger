package kinderledger.api.ledger

import org.springframework.stereotype.Component
import java.util.concurrent.locks.ReentrantLock
import javax.sql.DataSource

/**
 * The writer lock (plan §4.2): one writer at a time across threads (in-JVM lock) and across
 * processes sharing the database (PostgreSQL session advisory lock on a dedicated connection).
 */
@Component
class LedgerLock(private val dataSource: DataSource) {

    private val local = ReentrantLock()

    fun <T> withLock(block: () -> T): T {
        // Reentrant: a write that falls back to a reload already holds both locks.
        if (local.isHeldByCurrentThread) return block()
        local.lock()
        try {
            dataSource.connection.use { connection ->
                connection.createStatement().use { it.execute("select pg_advisory_lock($ADVISORY_KEY)") }
                try {
                    return block()
                } finally {
                    connection.createStatement().use { it.execute("select pg_advisory_unlock($ADVISORY_KEY)") }
                }
            }
        } finally {
            local.unlock()
        }
    }

    companion object {
        /** Arbitrary constant identifying the kinder-ledger writer lock. */
        const val ADVISORY_KEY = 0x4B4C_4544L // "KLED"
    }
}
