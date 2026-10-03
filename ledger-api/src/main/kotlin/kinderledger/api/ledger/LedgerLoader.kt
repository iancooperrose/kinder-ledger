package kinderledger.api.ledger

import kinderledger.domain.LedgerFormatException
import kinderledger.domain.LedgerValidator
import kinderledger.domain.LegacyMigration
import kinderledger.domain.Uuid7
import kinderledger.domain.csv.CsvLedgerCodec
import kinderledger.domain.csv.LedgerFile
import org.eclipse.jgit.errors.RepositoryNotFoundException
import org.slf4j.LoggerFactory
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate

/** Result of the most recent load, shown by readiness (see [LedgerHealthIndicator]). */
sealed interface LedgerLoadState {
    data object NotLoaded : LedgerLoadState
    data class Loaded(val rows: Int, val sha256: String, val dataCommit: String?) : LedgerLoadState
    data class Failed(val reason: String, val errors: List<String> = emptyList()) : LedgerLoadState
}

/**
 * Startup load (plan §4.1, D-28): read `kinder-ledger.csv`, migrate a v1 seed to v2 once, validate,
 * then replace `ledger_transaction` in one transaction. Any failure leaves the database as it was
 * and keeps readiness DOWN with the reason.
 */
@Component
@Order(0)
class LedgerLoader(
    private val properties: LedgerProperties,
    private val files: LedgerFileStore,
    private val repo: DataRepo,
    private val lock: LedgerLock,
    private val ledger: LedgerRepository,
    private val events: SystemEvents,
    private val tx: TransactionTemplate,
) : ApplicationRunner {

    private val log = LoggerFactory.getLogger(javaClass)

    @Volatile
    private var current: LedgerLoadState = LedgerLoadState.NotLoaded

    val state: LedgerLoadState get() = current

    override fun run(args: ApplicationArguments) {
        load()
    }

    fun load(): LedgerLoadState = lock.withLock {
        current = try {
            loadLocked()
        } catch (e: LedgerFormatException) {
            failed("ledger CSV is invalid: ${e.errors.size} error(s)", e.errors.map { it.toString() })
        } catch (e: Exception) {
            log.error("Ledger load failed", e)
            failed("ledger load failed: ${e.message}")
        }
        current
    }

    private fun loadLocked(): LedgerLoadState {
        if (!files.exists()) return failed("ledger file not found: ${properties.csvPath}")
        try {
            repo.requireRepo()
        } catch (_: RepositoryNotFoundException) {
            return failed("data dir is not a git repo (D-41): ${properties.dataDir}; run ops/init-data-repo.sh")
        }
        var text = files.read()
        val rows = when (val file = CsvLedgerCodec.read(text)) {
            is LedgerFile.V2 -> {
                LedgerValidator.validate(file.rows).takeIf { it.isNotEmpty() }?.let { throw LedgerFormatException(it) }
                file.rows.map { it.value }
            }
            is LedgerFile.V1 -> {
                val migrated = LegacyMigration.migrate(file.rows, Uuid7())
                text = CsvLedgerCodec.write(migrated)
                files.writeAtomically(text)
                val commit = repo.commitLedger("migrate ledger to csv v2 (${migrated.size} rows)")
                events.record("commit", "ok", "migrated ledger to csv v2", mapOf("rows" to migrated.size, "commit" to commit))
                log.info("Migrated {} to CSV v2 ({} rows, commit {})", properties.csvFile, migrated.size, commit)
                migrated
            }
        }
        tx.executeWithoutResult { ledger.replaceAll(rows) }
        val loaded = LedgerLoadState.Loaded(rows.size, LedgerFileStore.sha256(text), repo.head())
        events.record("load", "ok", "loaded ${rows.size} rows", mapOf("rows" to rows.size, "sha256" to loaded.sha256, "commit" to loaded.dataCommit))
        log.info("Loaded {} ledger rows from {}", rows.size, properties.csvPath)
        return loaded
    }

    private fun failed(reason: String, errors: List<String> = emptyList()): LedgerLoadState.Failed {
        log.error("{}{}", reason, errors.joinToString("") { "\n  $it" })
        runCatching { events.record("load", "failed", reason, mapOf("errors" to errors)) }
        return LedgerLoadState.Failed(reason, errors)
    }
}
