package kinderledger.api.ledger

import kinderledger.domain.AccountType
import kinderledger.domain.BalanceCalculator
import kinderledger.domain.Kind
import kinderledger.domain.LedgerOrdering
import kinderledger.domain.LedgerRow
import kinderledger.domain.Money
import kinderledger.domain.Owner
import kinderledger.domain.Status
import kinderledger.domain.Uuid7
import kinderledger.domain.csv.CsvLedgerCodec
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID

/** A row to add. `amount` is signed (D-05). */
data class NewEntry(
    val date: LocalDate,
    val description: String,
    val amount: Money,
    val owner: Owner,
    val type: AccountType,
    val kind: Kind,
    val rate: BigDecimal? = null,
)

/** One change to the ledger. A write applies its operations in order, all or nothing. */
sealed interface LedgerOperation {
    data class Insert(val entry: NewEntry) : LedgerOperation

    /** Owner, type and kind can't change; void the row and add a new one instead (plan §4.6). */
    data class Update(val id: UUID, val date: LocalDate? = null, val description: String? = null, val amount: Money? = null) : LedgerOperation
    data class Void(val id: UUID) : LedgerOperation
}

data class WriteRequest(
    val actor: String,
    val operations: List<LedgerOperation>,
    val acknowledgeNegativeBalance: Boolean = false,
    /** Extra database work done in the same transaction as the ledger rows (e.g. the override record). */
    val inTransaction: () -> Unit = {},
)

sealed interface LedgerWarning {
    /** A posted row whose balance this change made, or left, below $0 (D-24). */
    data class NegativeBalance(val id: UUID, val owner: Owner, val type: AccountType, val date: LocalDate, val balance: Money) : LedgerWarning

    /** Interest posted after a changed Savings row; it isn't recomputed (D-48, R-29). */
    data class InterestNotRecomputed(val id: UUID, val owner: Owner, val date: LocalDate, val amount: Money) : LedgerWarning
}

data class WriteResult(val rows: List<LedgerRow>, val warnings: List<LedgerWarning>, val dataCommit: String?)

class TransactionNotFoundException(val id: UUID) : RuntimeException("transaction $id not found")
class InvalidChangeException(message: String) : RuntimeException(message)
class NegativeBalanceException(val warnings: List<LedgerWarning.NegativeBalance>) :
    RuntimeException("change would take ${warnings.size} balance(s) below \$0; resend with acknowledgeNegativeBalance=true (D-51)")
class LedgerWriteFailedException(message: String, cause: Throwable) : RuntimeException(message, cause)

/**
 * The only way the ledger changes (plan §4.2). Under the writer lock: apply the operations, re-sort and
 * recompute balances, check warnings, write the CSV atomically (the source of truth, D-27), update the
 * database and edit history in one transaction, then commit the CSV to the data repo.
 */
@Component
class LedgerWriter(
    private val files: LedgerFileStore,
    private val repo: DataRepo,
    private val lock: LedgerLock,
    private val ledger: LedgerRepository,
    private val audit: AuditService,
    private val events: SystemEvents,
    private val loader: LedgerLoader,
    private val tx: TransactionTemplate,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val newId = Uuid7()

    fun write(request: WriteRequest): WriteResult = lock.withLock {
        require(request.operations.isNotEmpty()) { "a write needs at least one operation" }
        if (loader.state !is LedgerLoadState.Loaded) throw IllegalStateException("ledger is not loaded: ${loader.state}")

        val before = currentRows()
        val applied = apply(before, request.operations)
        val after = BalanceCalculator.recompute(LedgerOrdering.sort(applied.rows))
        val warnings = warnings(before, after, applied.changedIds)

        val negatives = warnings.filterIsInstance<LedgerWarning.NegativeBalance>()
        if (negatives.isNotEmpty() && !request.acknowledgeNegativeBalance) throw NegativeBalanceException(negatives)

        val previousText = CsvLedgerCodec.write(before)
        files.writeAtomically(CsvLedgerCodec.write(after))

        val byId = after.associateBy { it.id }
        val auditIds = try {
            tx.execute {
                ledger.replaceAll(after)
                request.inTransaction()
                applied.audits.map { (action, id, old) -> audit.record(request.actor, action, byId.getValue(id).owner, id, old, byId.getValue(id)) }
            }
        } catch (e: Exception) {
            recoverFromDatabaseFailure(previousText, e)
            throw LedgerWriteFailedException("database update failed; the change was not applied", e)
        }

        val commit = commit(request, applied, byId)
        commit?.let { audit.setDataCommit(auditIds, it) }
        WriteResult(applied.changedIds.map { byId.getValue(it) }, warnings, commit)
    }

    /**
     * The rows as they are in the CSV. If the file was edited by hand since the last load, reload first
     * so the write builds on the source of truth instead of overwriting the edit (R-22).
     */
    private fun currentRows(): List<LedgerRow> {
        val rows = ledger.findAll()
        if (files.read() == CsvLedgerCodec.write(rows)) return rows
        log.warn("kinder-ledger.csv changed outside the app; reloading before the write")
        events.record("load", "warning", "CSV changed outside the app; reloaded before a write")
        val state = loader.load()
        if (state !is LedgerLoadState.Loaded) throw IllegalStateException("ledger reload failed: $state")
        return ledger.findAll()
    }

    private data class Applied(val rows: List<LedgerRow>, val changedIds: List<UUID>, val audits: List<Triple<String, UUID, LedgerRow?>>)

    private fun apply(current: List<LedgerRow>, operations: List<LedgerOperation>): Applied {
        val rows = current.toMutableList()
        val changed = mutableListOf<UUID>()
        val audits = mutableListOf<Triple<String, UUID, LedgerRow?>>()
        fun indexOf(id: UUID) = rows.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: throw TransactionNotFoundException(id)

        for (op in operations) {
            when (op) {
                is LedgerOperation.Insert -> {
                    val e = op.entry
                    val row = LedgerRow(newId(), e.date, e.description, e.amount, Money.ZERO, e.owner, e.type, e.kind, e.rate, Status.POSTED)
                    rows += row // after every row with the same key: insertion order (plan §2)
                    changed += row.id
                    audits += Triple("create", row.id, null)
                }
                is LedgerOperation.Update -> {
                    val i = indexOf(op.id)
                    val old = rows[i]
                    if (!old.isPosted) throw InvalidChangeException("transaction ${op.id} is void and can't be edited")
                    val updated = old.copy(date = op.date ?: old.date, description = op.description ?: old.description, amount = op.amount ?: old.amount)
                    if (updated == old) throw InvalidChangeException("edit of ${op.id} changes nothing")
                    if (updated.date != old.date) {
                        rows.removeAt(i)
                        rows += updated // a re-dated row is placed like a new one
                    } else {
                        rows[i] = updated
                    }
                    changed += old.id
                    audits += Triple("edit", old.id, old)
                }
                is LedgerOperation.Void -> {
                    val i = indexOf(op.id)
                    val old = rows[i]
                    if (!old.isPosted) throw InvalidChangeException("transaction ${op.id} is already void")
                    rows[i] = old.copy(status = Status.VOID)
                    changed += old.id
                    audits += Triple("void", old.id, old)
                }
            }
        }
        return Applied(rows, changed.distinct(), audits)
    }

    /** Warnings are limited to the accounts this change touches, from the first changed row onwards. */
    private fun warnings(before: List<LedgerRow>, after: List<LedgerRow>, changedIds: List<UUID>): List<LedgerWarning> {
        val changed = changedIds.toSet()
        val oldBalance = before.associate { it.id to it.balance }
        val warnings = mutableListOf<LedgerWarning>()
        for ((account, rows) in after.groupBy { it.account }) {
            val first = rows.indexOfFirst { it.id in changed }.takeIf { it >= 0 } ?: continue
            val tail = rows.drop(first)
            tail.filter { it.isPosted && it.balance.isNegative() && (it.id in changed || it.balance != oldBalance[it.id]) }
                .mapTo(warnings) { LedgerWarning.NegativeBalance(it.id, it.owner, it.type, it.date, it.balance) }
            if (account.type == AccountType.SAVINGS) {
                tail.filter { it.isPosted && it.kind == Kind.INTEREST && it.id !in changed }
                    .mapTo(warnings) { LedgerWarning.InterestNotRecomputed(it.id, it.owner, it.date, it.amount) }
            }
        }
        return warnings
    }

    /** Puts the previous CSV back so the failed write leaves no trace; reloads only if that fails too (R-22). */
    private fun recoverFromDatabaseFailure(previousText: String, cause: Exception) {
        log.error("Database update failed after the CSV was written; restoring the previous CSV", cause)
        try {
            files.writeAtomically(previousText)
            events.record("write", "failed", "database update failed; previous CSV restored", mapOf("error" to cause.message))
        } catch (restore: Exception) {
            log.error("Could not restore the previous CSV; reloading the database from the CSV", restore)
            loader.load()
            events.record("write", "failed", "database update failed and CSV restore failed; reloaded from CSV", mapOf("error" to cause.message))
        }
    }

    /** A failed commit doesn't fail the write: the CSV and database agree, and the next commit picks it up. */
    private fun commit(request: WriteRequest, applied: Applied, byId: Map<UUID, LedgerRow>): String? {
        val message = applied.audits.joinToString("\n") { (action, id, _) ->
            val row = byId.getValue(id)
            "$action $id by ${request.actor}: ${row.description} ${row.amount}"
        }
        return try {
            repo.commitLedger(message, author = request.actor)
        } catch (e: Exception) {
            log.error("Data repo commit failed", e)
            events.record("commit", "failed", "data repo commit failed: ${e.message}")
            null
        }
    }
}
