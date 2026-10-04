package kinderledger.api.admin

import kinderledger.api.ledger.InvalidChangeException
import kinderledger.api.ledger.LedgerLock
import kinderledger.api.ledger.LedgerOperation
import kinderledger.api.ledger.LedgerRepository
import kinderledger.api.ledger.LedgerWriter
import kinderledger.api.ledger.NewEntry
import kinderledger.api.ledger.TransactionNotFoundException
import kinderledger.api.ledger.WriteRequest
import kinderledger.api.ledger.WriteResult
import kinderledger.domain.AccountType
import kinderledger.domain.Kind
import kinderledger.domain.Money
import kinderledger.domain.Owner
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

data class AdjustmentResult(val computed: Money, val verified: Money, val difference: Money, val write: WriteResult?)

/** Admin entries (plan §4.6). Validation here; every change goes through [LedgerWriter]. */
@Service
class TransactionService(
    private val lock: LedgerLock,
    private val writer: LedgerWriter,
    private val ledger: LedgerRepository,
    private val clock: Clock,
) {
    /** Deposit or withdrawal; [amount] is the positive size, the sign comes from [kind]. */
    fun create(actor: String, owner: Owner, type: AccountType, date: LocalDate, description: String, amount: Money, kind: Kind, acknowledge: Boolean): WriteResult {
        if (kind != Kind.DEPOSIT && kind != Kind.WITHDRAWAL) throw IllegalArgumentException("kind must be deposit or withdrawal")
        if (!amount.isPositive()) throw IllegalArgumentException("amount must be more than 0.00; the kind sets the sign")
        checkDate(date)
        val signed = if (kind == Kind.WITHDRAWAL) -amount else amount
        return writer.write(WriteRequest(actor, listOf(LedgerOperation.Insert(NewEntry(date, checkDescription(description), signed, owner, type, kind))), acknowledge))
    }

    /** Edit date, description or the signed amount; the sign must still fit the row's kind. */
    fun edit(actor: String, id: UUID, date: LocalDate?, description: String?, amount: Money?, acknowledge: Boolean): WriteResult = lock.withLock {
        val row = ledger.findAll().firstOrNull { it.id == id } ?: throw TransactionNotFoundException(id)
        date?.let(::checkDate)
        amount?.let { checkSign(row.kind, it) }
        writer.write(WriteRequest(actor, listOf(LedgerOperation.Update(id, date, description?.let(::checkDescription), amount)), acknowledge))
    }

    fun void(actor: String, id: UUID, acknowledge: Boolean): WriteResult =
        writer.write(WriteRequest(actor, listOf(LedgerOperation.Void(id)), acknowledge))

    /**
     * Audit (plan §4.6, D-04): posts the difference between a verified balance and the computed balance
     * as of [asOf] (posted rows dated on or before it). A zero difference posts nothing.
     */
    fun adjust(actor: String, owner: Owner, type: AccountType, asOf: LocalDate, verified: Money, acknowledge: Boolean): AdjustmentResult = lock.withLock {
        checkDate(asOf)
        val computed = ledger.findAll()
            .filter { it.owner == owner && it.type == type && it.isPosted && !it.date.isAfter(asOf) }
            .fold(Money.ZERO) { sum, r -> sum + r.amount }
        val difference = verified - computed
        if (difference.isZero()) return@withLock AdjustmentResult(computed, verified, difference, null)
        val entry = NewEntry(asOf, AUDIT_DESCRIPTION, difference, owner, type, Kind.ADJUSTMENT)
        AdjustmentResult(computed, verified, difference, writer.write(WriteRequest(actor, listOf(LedgerOperation.Insert(entry)), acknowledge)))
    }

    private fun checkDate(date: LocalDate) {
        if (date.isAfter(LocalDate.now(clock))) throw IllegalArgumentException("date $date is in the future")
    }

    private fun checkDescription(text: String): String {
        val d = text.trim()
        if (d.isEmpty()) throw IllegalArgumentException("description is required")
        if (d.length > 200) throw IllegalArgumentException("description must be at most 200 characters")
        if (d.any { it.isISOControl() }) throw IllegalArgumentException("description can't contain line breaks or control characters")
        return d
    }

    private fun checkSign(kind: Kind, amount: Money) {
        val ok = when (kind) {
            Kind.WITHDRAWAL -> amount.isNegative()
            Kind.DEPOSIT, Kind.ALLOWANCE, Kind.INTEREST, Kind.OPENING -> amount.isPositive()
            Kind.ADJUSTMENT, Kind.TRANSFER -> !amount.isZero()
        }
        if (!ok) throw InvalidChangeException("amount $amount doesn't fit a ${kind.code} row (withdrawals are negative, deposits positive)")
    }

    companion object {
        const val AUDIT_DESCRIPTION = "Audit (reconciliation)"
    }
}
