package kinderledger.domain

import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth

/** A savings tier: `min` inclusive, `max` exclusive (null = no upper bound); null rate = market rate (D-23). */
data class InterestTier(val min: Money, val max: Money?, val monthlyRate: BigDecimal?, val label: String) {
    operator fun contains(balance: Money) = balance >= min && (max == null || balance < max)
}

data class PlannedInterest(
    val sunday: LocalDate,
    val owner: Owner,
    /** Savings balance before interest, which picks both the rate and the label (R-18). */
    val balance: Money,
    val rate: BigDecimal,
    val amount: Money,
    val label: String,
)

sealed interface InterestOutcome {
    val owner: Owner

    data class Post(val interest: PlannedInterest) : InterestOutcome {
        override val owner get() = interest.owner
    }

    data class Skip(override val owner: Owner, val reason: SkipReason, val balance: Money) : InterestOutcome
}

enum class SkipReason(val code: String) {
    NOT_PAYABLE("not-payable"), // 21 or older
    ALREADY_POSTED("already-posted"),
    NOT_POSITIVE("not-positive"), // no interest on $0 or negative balances (D-24)
    ROUNDS_TO_ZERO("rounds-to-zero"),
    MARKET_RATE_MISSING("market-rate-missing"), // ≥ $10,000 and no market rate entered (D-23)
}

/** Monthly savings interest (requirements; plan §4.5). */
object Interest {

    fun isLastSundayOfMonth(date: LocalDate) = date.dayOfWeek == DayOfWeek.SUNDAY && date.plusWeeks(1).month != date.month

    fun lastSundayOf(month: YearMonth): LocalDate =
        generateSequence(month.atEndOfMonth()) { it.minusDays(1) }.first { it.dayOfWeek == DayOfWeek.SUNDAY }

    fun tierFor(balance: Money, tiers: List<InterestTier>): InterestTier =
        tiers.firstOrNull { balance in it } ?: error("no interest tier covers $balance")

    /** Interest for one child's Savings on [sunday] at pre-interest [balance]. */
    fun calculate(owner: Owner, sunday: LocalDate, balance: Money, tiers: List<InterestTier>, marketRate: BigDecimal?): InterestOutcome {
        if (!Allowance.isPayable(owner, sunday)) return InterestOutcome.Skip(owner, SkipReason.NOT_PAYABLE, balance)
        if (!balance.isPositive()) return InterestOutcome.Skip(owner, SkipReason.NOT_POSITIVE, balance)
        val tier = tierFor(balance, tiers)
        val rate = tier.monthlyRate ?: marketRate ?: return InterestOutcome.Skip(owner, SkipReason.MARKET_RATE_MISSING, balance)
        val amount = balance.times(rate)
        if (amount.isZero()) return InterestOutcome.Skip(owner, SkipReason.ROUNDS_TO_ZERO, balance)
        return InterestOutcome.Post(PlannedInterest(sunday, owner, balance, rate.setScale(4), amount, tier.label))
    }

    /** Savings balance before interest on [sunday]: posted Savings rows dated on or before it, except that day's interest. */
    fun balanceBefore(owner: Owner, sunday: LocalDate, rows: List<LedgerRow>): Money =
        rows.filter { it.owner == owner && it.type == AccountType.SAVINGS && it.isPosted && !it.date.isAfter(sunday) }
            .filterNot { it.kind == Kind.INTEREST && it.date == sunday }
            .map { it.amount }
            .sum()

    /** True if the child's Savings has any interest row (posted or void) in that month, as with allowance (D-64). */
    fun hasInterestIn(owner: Owner, month: YearMonth, rows: List<LedgerRow>): Boolean =
        rows.any { it.owner == owner && it.type == AccountType.SAVINGS && it.kind == Kind.INTEREST && YearMonth.from(it.date) == month }

    /** Catch-up step for one Sunday: an outcome per child, or nothing if it isn't the month's last Sunday. */
    fun planFor(sunday: LocalDate, rows: List<LedgerRow>, tiers: List<InterestTier>, marketRate: BigDecimal?): List<InterestOutcome> {
        if (!isLastSundayOfMonth(sunday)) return emptyList()
        return Owner.entries.map { owner ->
            val balance = balanceBefore(owner, sunday, rows)
            if (hasInterestIn(owner, YearMonth.from(sunday), rows)) {
                InterestOutcome.Skip(owner, SkipReason.ALREADY_POSTED, balance)
            } else {
                calculate(owner, sunday, balance, tiers, marketRate)
            }
        }
    }

    /** The seeded tiers (requirements table), for tests and as documentation. The API reads them from `interest_tier`. */
    val DEFAULT_TIERS = listOf(
        InterestTier(Money.of("0.00"), Money.of("1000.00"), BigDecimal("0.0200"), "Interest (26.82% APR)"),
        InterestTier(Money.of("1000.00"), Money.of("2000.00"), BigDecimal("0.0150"), "Interest (18.56% APR)"),
        InterestTier(Money.of("2000.00"), Money.of("3000.00"), BigDecimal("0.0100"), "Interest (12.68% APR)"),
        InterestTier(Money.of("3000.00"), Money.of("5000.00"), BigDecimal("0.0050"), "Interest (6.17% APR)"),
        InterestTier(Money.of("5000.00"), Money.of("10000.00"), BigDecimal("0.0025"), "Interest (3.04% APR)"),
        InterestTier(Money.of("10000.00"), null, null, "Interest (Market APR)"),
    )
}
