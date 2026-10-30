package kinderledger.api.ledger

import jakarta.annotation.PreDestroy
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Configuration
import org.springframework.context.event.EventListener
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.LocalDate
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pushes the data repo after every commit, in the background (plan §4.2 step 9). A failed push never
 * fails a request: it's logged to `system_event` and retried hourly. With no remote set, push is
 * skipped with a single warning (D-41).
 */
@Component
class DataRepoPusher(private val repo: DataRepo, private val properties: LedgerProperties, private val events: SystemEvents) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val executor = Executors.newSingleThreadExecutor { Thread(it, "data-repo-push").apply { isDaemon = true } }
    private val queued = AtomicBoolean(false)
    private val warnedNoRemote = AtomicBoolean(false)

    private val failed = AtomicBoolean(false)

    /** The last push failed; the hourly retry pushes again. */
    val lastFailed get() = failed.get()

    @EventListener
    fun onCommit(@Suppress("UNUSED_PARAMETER") event: DataCommitted) {
        request()
    }

    /** Queues a push; one queued push covers every commit made before it runs. */
    fun request(): Future<*>? {
        if (!properties.dataRepo.enabled) {
            if (warnedNoRemote.compareAndSet(false, true)) {
                log.warn("DATA_REPO_REMOTE is not set; the data repo is not pushed anywhere")
                runCatching { events.record("push", "warning", "DATA_REPO_REMOTE is not set; the data repo is not pushed") }
            }
            return null
        }
        if (!queued.compareAndSet(false, true)) return null
        return executor.submit {
            queued.set(false)
            pushNow()
        }
    }

    /** Pushes on the calling thread. Returns true on success. */
    fun pushNow(): Boolean {
        if (!properties.dataRepo.enabled) return false
        return try {
            val result = repo.push(properties.dataRepo)
            if (failed.getAndSet(false)) events.record("push", "ok", "data repo pushed after earlier failures: $result")
            true
        } catch (e: Exception) {
            log.error("Data repo push failed; retrying hourly", e)
            runCatching { events.record("push", "failed", "data repo push failed: ${e.message}") }
            failed.set(true)
            false
        }
    }

    @PreDestroy
    fun stop() {
        executor.shutdown()
    }
}

/**
 * Commits the nightly dumps the `backup` container wrote to `backups/` (plan Phase 9), under the writer
 * lock because a commit takes the whole index. The commit triggers a push.
 */
@Component
class BackupCommitter(private val repo: DataRepo, private val lock: LedgerLock, private val events: SystemEvents, private val clock: Clock) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun commit(): String? = try {
        val commit = lock.withLock { repo.commitBackups("backups ${LocalDate.now(clock)}") }
        if (commit != null) events.record("backup", "ok", "committed backups", mapOf("commit" to commit))
        commit
    } catch (e: Exception) {
        log.error("Committing backups failed", e)
        runCatching { events.record("backup", "failed", "committing backups failed: ${e.message}") }
        null
    }
}

/** 02:30 backups commit (after the 02:15 dump) and the hourly push retry. Off in tests, like the allowance jobs. */
@Configuration
@EnableScheduling
@ConditionalOnProperty("ledger.scheduling.enabled", havingValue = "true", matchIfMissing = true)
class DataRepoSchedule(private val backups: BackupCommitter, private val pusher: DataRepoPusher) {

    @Scheduled(cron = BACKUP_COMMIT_CRON, zone = "\${ledger.zone}")
    fun commitBackups() {
        backups.commit()
    }

    @Scheduled(cron = PUSH_RETRY_CRON, zone = "\${ledger.zone}")
    fun retryPush() {
        if (pusher.lastFailed) pusher.request()
    }

    companion object {
        const val BACKUP_COMMIT_CRON = "0 30 2 * * *"
        const val PUSH_RETRY_CRON = "0 43 * * * *"
    }
}
