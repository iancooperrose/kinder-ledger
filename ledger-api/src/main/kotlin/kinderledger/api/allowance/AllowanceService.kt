package kinderledger.api.allowance

import kinderledger.api.ledger.AuditService
import kinderledger.api.ledger.LedgerLock
import kinderledger.api.ledger.LedgerOperation
import kinderledger.api.ledger.LedgerRepository
import kinderledger.api.ledger.LedgerWarning
import kinderledger.api.ledger.LedgerWriter
import kinderledger.api.ledger.NewEntry
import kinderledger.api.ledger.SystemEvents
import kinderledger.api.ledger.WriteRequest
import kinderledger.domain.AccountType
import kinderledger.domain.Allowance
import kinderledger.domain.AllowanceMode
import kinderledger.domain.CatchUpPlanner
import kinderledger.domain.Kind
import kinderledger.domain.LedgerRow
import kinderledger.domain.Money
import kinderledger.domain.Owner
import kinderledger.domain.PlannedAllowance
import kinderledger.domain.Interest
import kinderledger.domain.InterestOutcome
import kinderledger.domain.PlannedInterest
import kinderledger.domain.SkipReason
import kinderledger.api.interest.InterestSettingsService
import kinderledger.api.interest.toEntry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.DayOfWeek
import java.time.LocalDate

/** A rule that stops an override being set (422, plan §5). */
class OverrideNotAllowedException(val code: String, message: String) : RuntimeException(message)

data class CatchUpResult(
    val today: LocalDate,
    val dryRun: Boolean,
    val rows: List<PlannedAllowance>,
    val interest: List<PlannedInterest> = emptyList(),
    /** Interest that couldn't be posted for a reason the admin should see (market rate missing). */
    val interestWarnings: List<InterestOutcome.Skip> = emptyList(),
)
data class OverrideChange(val override: AllowanceOverride?, val changed: List<LedgerRow>, val warnings: List<LedgerWarning>)

data class ScheduleEntry(
    val sunday: LocalDate,
    val age: Int,
    val payable: Boolean,
    val mode: AllowanceMode,
    val reason: String?,
    val canWithhold: Boolean,
    val posted: Boolean,
    val spending: Money?,
    val savings: Money?,
)

/** Allowance posting, catch-up and withholding (plan §4.3, §4.4). Every change goes through [LedgerWriter]. */
@Service
class AllowanceService(
    private val lock: LedgerLock,
    private val writer: LedgerWriter,
    private val ledger: LedgerRepository,
    private val overrides: OverrideRepository,
    private val settings: SettingsRepository,
    private val audit: AuditService,
    private val events: SystemEvents,
    private val tx: TransactionTemplate,
    private val clock: Clock,
    private val interestSettings: InterestSettingsService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Posts every missed Sunday after the cutoff, oldest first (D-44): that Sunday's allowance in one write,
     * then, on the last Sunday of a month, Savings interest in a second write (plan §4.5).
     * Idempotent: an account with any allowance row that Sunday, or any interest row that month (posted or
     * void), is skipped. With [dryRun] it works on an in-memory copy and writes nothing; the interest it
     * shows includes the allowance it would post first.
     */
    fun catchUp(dryRun: Boolean = false, trigger: String = "manual"): CatchUpResult = lock.withLock {
        val today = LocalDate.now(clock)
        val after = settings.catchUpAfter()
        val interestConfig = interestSettings.current()
        val working = ledger.findAll().toMutableList()
        val posted = mutableListOf<PlannedAllowance>()
        val interest = mutableListOf<PlannedInterest>()
        val warnings = mutableListOf<InterestOutcome.Skip>()
        for (sunday in CatchUpPlanner.sundays(after, today)) {
            val existing = working.filter { it.kind == Kind.ALLOWANCE && it.date == sunday }.map { it.account }.toSet()
            val rows = CatchUpPlanner.plan(sunday, existing, overrides.forSunday(sunday))
            if (rows.isNotEmpty()) {
                working += if (dryRun) rows.map { it.toEntry().toRow() } else write(rows.map { it.toEntry() })
                posted += rows
            }
            val outcomes = Interest.planFor(sunday, working, interestConfig.tiers, interestConfig.marketMonthlyRate)
            val due = outcomes.filterIsInstance<InterestOutcome.Post>().map { it.interest }
            if (due.isNotEmpty()) {
                working += if (dryRun) due.map { it.toEntry().toRow() } else write(due.map { it.toEntry() })
                interest += due
            }
            warnings += outcomes.filterIsInstance<InterestOutcome.Skip>().filter { it.reason == SkipReason.MARKET_RATE_MISSING }
        }
        if (!dryRun) record(trigger, posted, interest, warnings)
        CatchUpResult(today, dryRun, posted, interest, warnings)
    }

    private fun write(entries: List<NewEntry>): List<LedgerRow> =
        writer.write(WriteRequest(SYSTEM, entries.map { LedgerOperation.Insert(it) }, acknowledgeNegativeBalance = true)).rows

    private fun record(trigger: String, posted: List<PlannedAllowance>, interest: List<PlannedInterest>, warnings: List<InterestOutcome.Skip>) {
        val sundays = posted.map { it.sunday }.distinct()
        events.record(
            "job", "ok",
            "catch-up ($trigger): posted ${posted.size} allowance rows for ${sundays.size} Sunday(s) and ${interest.size} interest row(s)",
            mapOf("trigger" to trigger, "sundays" to sundays.map { it.toString() }, "interest" to interest.map { "${it.owner.slug} ${it.sunday} ${it.amount}" }),
        )
        for (w in warnings) {
            events.record("interest", "warning", "no interest for ${w.owner.nickname}: Savings ${w.balance} is in the market tier and no market rate is set (D-23)", mapOf("owner" to w.owner.slug))
        }
        if (posted.isNotEmpty() || interest.isNotEmpty()) log.info("Catch-up ({}) posted {} allowance and {} interest rows", trigger, posted.size, interest.size)
    }

    /** Sets half or none for a 13+ child's Sunday. If that Sunday is already posted, the rows are adjusted (D-22). */
    fun setOverride(actor: String, owner: Owner, sunday: LocalDate, mode: AllowanceMode, reason: String): OverrideChange = lock.withLock {
        require(mode != AllowanceMode.FULL) { "full is the default; clear the override instead" }
        if (reason.isBlank()) throw IllegalArgumentException("a reason is required")
        checkOverridable(owner, sunday)
        val previous = overrides.find(owner, sunday)
        val record = AllowanceOverride(owner, sunday, mode, reason.trim(), actor)
        val change = applyMode(actor, owner, sunday, mode) {
            overrides.upsert(record)
            audit.recordRaw(actor, "override_set", owner, null, previous?.let(::json), json(record))
        }
        change.copy(override = record)
    }

    /** Back to full rate. If that Sunday is already posted, the rows are adjusted (D-22). */
    fun clearOverride(actor: String, owner: Owner, sunday: LocalDate): OverrideChange = lock.withLock {
        val previous = overrides.find(owner, sunday) ?: throw NoSuchElementException("no override for ${owner.slug} on $sunday")
        applyMode(actor, owner, sunday, AllowanceMode.FULL) {
            overrides.delete(owner, sunday)
            audit.recordRaw(actor, "override_cleared", owner, null, json(previous), null)
        }
    }

    /** Past and coming Sundays for one child, with what was or will be paid. */
    fun schedule(owner: Owner, past: Int, next: Int): List<ScheduleEntry> {
        val today = LocalDate.now(clock)
        val thisWeek = if (today.dayOfWeek == DayOfWeek.SUNDAY) today else today.with(java.time.temporal.TemporalAdjusters.previous(DayOfWeek.SUNDAY))
        val sundays = (-(past - 1)..next).map { thisWeek.plusWeeks(it.toLong()) }
        val after = settings.catchUpAfter()
        val stored = overrides.between(owner, sundays.first(), sundays.last())
        val rows = ledger.findAll().filter { it.owner == owner && it.kind == Kind.ALLOWANCE && it.date in sundays.toSet() }.groupBy { it.date }
        return sundays.map { sunday ->
            val o = stored[sunday]
            val mode = Allowance.effectiveMode(owner, sunday, o?.mode ?: AllowanceMode.FULL)
            val posted = rows[sunday]
            fun amount(type: AccountType): Money? =
                if (posted != null) {
                    posted.filter { it.type == type && it.isPosted }.map { it.amount }.takeIf { it.isNotEmpty() }?.reduce(Money::plus)
                } else {
                    Allowance.plan(owner, sunday, mode).firstOrNull { it.type == type }?.amount
                }
            ScheduleEntry(
                sunday = sunday,
                age = Allowance.ageOn(owner, sunday),
                payable = Allowance.isPayable(owner, sunday),
                mode = mode,
                reason = o?.reason,
                canWithhold = Allowance.isPayable(owner, sunday) && Allowance.canWithhold(owner, sunday) && sunday.isAfter(after),
                posted = posted != null,
                spending = amount(AccountType.SPENDING),
                savings = amount(AccountType.SAVINGS),
            )
        }
    }

    private fun checkOverridable(owner: Owner, sunday: LocalDate) {
        if (sunday.dayOfWeek != DayOfWeek.SUNDAY) throw IllegalArgumentException("$sunday is not a Sunday")
        if (!Allowance.isPayable(owner, sunday)) throw OverrideNotAllowedException("override-not-payable", "${owner.nickname} gets no allowance on $sunday")
        if (!Allowance.canWithhold(owner, sunday)) {
            throw OverrideNotAllowedException("override-under-13", "${owner.nickname} is under 13 on $sunday; withholding applies from 13 (D-22)")
        }
        val after = settings.catchUpAfter()
        if (!sunday.isAfter(after)) {
            throw OverrideNotAllowedException("override-before-app", "$sunday is in the imported history (up to $after); edit the transaction instead")
        }
    }

    /**
     * Makes the Sunday's allowance rows match [mode] (plan §4.3), account by account: not posted yet →
     * nothing to do, catch-up will honour the override. Otherwise each account's posted row is edited to
     * the planned amount and description, voided if the plan has none (Spending withheld to none), or
     * posted fresh where the plan has a row but none is posted. Savings is never withheld (D-98), so
     * saving the same override again also repairs rows posted under the old rule. [dbWork] runs in the
     * same transaction.
     */
    private fun applyMode(actor: String, owner: Owner, sunday: LocalDate, mode: AllowanceMode, dbWork: () -> Unit): OverrideChange {
        val rows = ledger.findAll().filter { it.owner == owner && it.date == sunday && it.kind == Kind.ALLOWANCE }
        val operations = if (rows.isEmpty()) emptyList() else operationsFor(rows, Allowance.plan(owner, sunday, mode))
        if (operations.isEmpty()) {
            tx.executeWithoutResult { dbWork() }
            return OverrideChange(null, emptyList(), emptyList())
        }
        val result = writer.write(WriteRequest(actor, operations, acknowledgeNegativeBalance = true, inTransaction = dbWork))
        return OverrideChange(null, result.rows, result.warnings)
    }

    private fun operationsFor(rows: List<LedgerRow>, planned: List<PlannedAllowance>): List<LedgerOperation> {
        val posted = rows.filter { it.isPosted }
        return AccountType.entries.flatMap { type ->
            val plan = planned.firstOrNull { it.type == type }
            val accountRows = posted.filter { it.type == type }
            val row = accountRows.firstOrNull()
            // Withheld to none voids every posted row of the account; an edit changes only the first (duplicates, R-28).
            when {
                plan == null -> accountRows.map { LedgerOperation.Void(it.id) }
                row == null -> listOf(LedgerOperation.Insert(plan.toEntry()))
                row.amount == plan.amount && row.description == plan.description -> emptyList()
                else -> listOf(LedgerOperation.Update(row.id, amount = plan.amount, description = plan.description))
            }
        }
    }

    private fun json(o: AllowanceOverride) =
        """{"owner":"${o.owner.slug}","sunday":"${o.sunday}","mode":"${o.mode.code}","reason":${quote(o.reason)}}"""

    private fun quote(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r") + "\""

    companion object {
        /** Author of scheduled postings in the CSV history and edit history. */
        const val SYSTEM = "system"
    }
}

fun PlannedAllowance.toEntry() = NewEntry(sunday, description, amount, owner, type, Kind.ALLOWANCE)

/** A not-yet-written row, for dry-run balance calculations only. */
private fun NewEntry.toRow() = LedgerRow(java.util.UUID(0, 0), date, description, amount, Money.ZERO, owner, type, kind, rate, kinderledger.domain.Status.POSTED)
