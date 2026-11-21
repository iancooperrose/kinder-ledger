package kinderledger.domain

import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.Period
import java.time.temporal.TemporalAdjusters

/** A week's allowance setting (D-22, D-46). FULL is the default and is never stored. */
enum class AllowanceMode(val code: String) {
    FULL("full"),
    HALF("half"),
    NONE("none");

    companion object {
        fun byCode(code: String) = entries.firstOrNull { it.code == code }
    }
}

/** One allowance row to post. */
data class PlannedAllowance(val sunday: LocalDate, val owner: Owner, val type: AccountType, val amount: Money, val description: String)

/** Allowance rules (requirements; D-20, D-21, D-22, D-46, D-52). */
object Allowance {
    const val FULL_DESCRIPTION = "Allowance"
    const val HALF_DESCRIPTION = "Allowance (half – withheld)"
    const val WITHHOLD_AGE = 13
    const val LAST_AGE = 21

    private val HALF = BigDecimal("0.50")
    private val FULL = BigDecimal("1.00")

    /** Age by calendar birthday (R-05), not days / 365. */
    fun ageOn(owner: Owner, date: LocalDate): Int = Period.between(owner.dateOfBirth, date).years

    /** Allowance is paid every Sunday before the 21st birthday (D-20). */
    fun isPayable(owner: Owner, sunday: LocalDate): Boolean =
        sunday.dayOfWeek == DayOfWeek.SUNDAY && !sunday.isBefore(owner.dateOfBirth) && sunday.isBefore(owner.dateOfBirth.plusYears(LAST_AGE.toLong()))

    /** Withholding applies only at 13+ (D-22). */
    fun canWithhold(owner: Owner, sunday: LocalDate): Boolean = ageOn(owner, sunday) >= WITHHOLD_AGE

    /** The mode that actually applies: overrides are ignored under 13. */
    fun effectiveMode(owner: Owner, sunday: LocalDate, requested: AllowanceMode): AllowanceMode =
        if (canWithhold(owner, sunday)) requested else AllowanceMode.FULL

    /**
     * One account's amount: under 13 age × $0.50; 13+ age × $1.00. Withholding applies to **Spending only**
     * (D-98): half is age × $0.50 and none is nothing; Savings always gets the full amount.
     */
    fun amount(owner: Owner, sunday: LocalDate, mode: AllowanceMode, type: AccountType): Money? {
        val age = ageOn(owner, sunday).toBigDecimal()
        val full = Money.of(age * if (canWithhold(owner, sunday)) FULL else HALF)
        if (type == AccountType.SAVINGS) return full
        return when (effectiveMode(owner, sunday, mode)) {
            AllowanceMode.NONE -> null
            AllowanceMode.HALF -> Money.of(age * HALF)
            AllowanceMode.FULL -> full
        }
    }

    /**
     * The rows a Sunday posts for one child: Spending, then Savings. Empty if not payable. Withheld to half,
     * Spending is `Allowance (half – withheld)`; withheld to none, there's no Spending row. Savings is always
     * a full `Allowance` row (D-98).
     */
    fun plan(owner: Owner, sunday: LocalDate, mode: AllowanceMode = AllowanceMode.FULL): List<PlannedAllowance> {
        if (!isPayable(owner, sunday)) return emptyList()
        val effective = effectiveMode(owner, sunday, mode)
        return AccountType.entries.mapNotNull { type ->
            amount(owner, sunday, effective, type)?.let { amount ->
                val withheld = type == AccountType.SPENDING && effective == AllowanceMode.HALF
                PlannedAllowance(sunday, owner, type, amount, if (withheld) HALF_DESCRIPTION else FULL_DESCRIPTION)
            }
        }
    }
}

/** What catch-up should post (plan §4.4). Pure, so it can be tested across years without a database. */
object CatchUpPlanner {

    /** Sundays strictly after [after], up to and including [today]. */
    fun sundays(after: LocalDate, today: LocalDate): List<LocalDate> =
        generateSequence(after.with(TemporalAdjusters.next(DayOfWeek.SUNDAY))) { it.plusWeeks(1) }
            .takeWhile { !it.isAfter(today) }
            .toList()

    /**
     * Rows to post for [sunday]. [existing] holds the accounts that already have an allowance row that day,
     * posted or void: a Sunday is posted at most once per child and account, and a voided allowance isn't
     * re-posted. A `none` override posts no Spending row; Savings is still posted (D-98).
     */
    fun plan(sunday: LocalDate, existing: Set<Account>, overrides: Map<Owner, AllowanceMode>): List<PlannedAllowance> =
        Owner.entries.flatMap { owner ->
            Allowance.plan(owner, sunday, overrides[owner] ?: AllowanceMode.FULL).filter { Account(it.owner, it.type) !in existing }
        }
}
