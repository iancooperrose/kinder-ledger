package kinderledger.domain

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kinderledger.domain.Interest.DEFAULT_TIERS
import kinderledger.domain.Owner.CONNOR
import kinderledger.domain.Owner.KATHLEEN
import kinderledger.domain.TestSupport.row
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth

/** Savings interest (plan §4.5, Phase 6). */
class InterestTest {

    private fun d(s: String) = LocalDate.parse(s)
    private fun post(balance: String, owner: Owner = KATHLEEN, sunday: String = "2026-10-25", market: String? = null) =
        Interest.calculate(owner, d(sunday), Money.of(balance), DEFAULT_TIERS, market?.let(::BigDecimal))

    @ParameterizedTest
    @CsvSource("2026-10-25,true", "2026-11-29,true", "2027-01-31,true", "2026-10-18,false", "2026-10-31,false", "2026-11-01,false", "2027-02-28,true")
    fun `last Sunday of the month`(date: String, last: Boolean) {
        Interest.isLastSundayOfMonth(d(date)) shouldBe last
    }

    @Test
    fun `last Sunday of a month`() {
        Interest.lastSundayOf(YearMonth.of(2026, 10)) shouldBe d("2026-10-25")
        Interest.lastSundayOf(YearMonth.of(2027, 1)) shouldBe d("2027-01-31")
    }

    @ParameterizedTest(name = "{0} -> {1} {2}")
    @CsvSource(
        "999.99,0.0200,Interest (26.82% APR)",
        "1000.00,0.0150,Interest (18.56% APR)",
        "1999.99,0.0150,Interest (18.56% APR)",
        "2000.00,0.0100,Interest (12.68% APR)",
        "2999.99,0.0100,Interest (12.68% APR)",
        "3000.00,0.0050,Interest (6.17% APR)",
        "4999.99,0.0050,Interest (6.17% APR)",
        "5000.00,0.0025,Interest (3.04% APR)",
        "9999.99,0.0025,Interest (3.04% APR)",
    )
    fun `tier boundaries are inclusive at the lower bound, and label and rate come from the same balance (R-18)`(balance: String, rate: String, label: String) {
        val p = post(balance).shouldBeInstanceOf<InterestOutcome.Post>().interest
        p.rate shouldBe BigDecimal(rate)
        p.label shouldBe label
        p.amount shouldBe Money.of(BigDecimal(balance) * BigDecimal(rate))
    }

    @Test
    fun `amounts round half-up to cents`() {
        post("3691.07").shouldBeInstanceOf<InterestOutcome.Post>().interest.amount shouldBe Money.of("18.46") // 18.45535
        post("4827.36").shouldBeInstanceOf<InterestOutcome.Post>().interest.amount shouldBe Money.of("24.14") // 24.1368
        post("7052.64", owner = CONNOR).shouldBeInstanceOf<InterestOutcome.Post>().interest.amount shouldBe Money.of("17.63") // 17.6316
    }

    @Test
    fun `no interest on zero, negative, or tiny balances`() {
        post("0.00").shouldBeInstanceOf<InterestOutcome.Skip>().reason shouldBe SkipReason.NOT_POSITIVE
        post("-18.36").shouldBeInstanceOf<InterestOutcome.Skip>().reason shouldBe SkipReason.NOT_POSITIVE
        post("0.24").shouldBeInstanceOf<InterestOutcome.Skip>().reason shouldBe SkipReason.ROUNDS_TO_ZERO // 0.0048
        post("0.25").shouldBeInstanceOf<InterestOutcome.Post>().interest.amount shouldBe Money.of("0.01")
    }

    @Test
    fun `market tier needs a manually entered rate (D-23)`() {
        post("10000.00").shouldBeInstanceOf<InterestOutcome.Skip>().reason shouldBe SkipReason.MARKET_RATE_MISSING
        val p = post("12345.67", market = "0.0030").shouldBeInstanceOf<InterestOutcome.Post>().interest
        p.rate shouldBe BigDecimal("0.0030")
        p.amount shouldBe Money.of("37.04") // 37.03701
        p.label shouldBe "Interest (Market APR)"
    }

    @Test
    fun `no interest from the 21st birthday`() {
        post("500.00", owner = CONNOR, sunday = "2032-03-28").shouldBeInstanceOf<InterestOutcome.Post>()
        post("500.00", owner = CONNOR, sunday = "2032-04-25").shouldBeInstanceOf<InterestOutcome.Skip>().reason shouldBe SkipReason.NOT_PAYABLE
    }

    @Test
    fun `pre-interest balance counts posted savings up to the Sunday, excluding that day's interest`() {
        val rows = listOf(
            row("2026-10-04", "100.00", owner = KATHLEEN, type = AccountType.SAVINGS, kind = Kind.ALLOWANCE),
            row("2026-10-11", "50.00", owner = KATHLEEN, type = AccountType.SAVINGS, status = Status.VOID),
            row("2026-10-11", "7.00", owner = KATHLEEN, type = AccountType.SPENDING),
            row("2026-10-25", "10.00", owner = KATHLEEN, type = AccountType.SAVINGS, kind = Kind.ALLOWANCE),
            row("2026-10-25", "2.20", owner = KATHLEEN, type = AccountType.SAVINGS, kind = Kind.INTEREST),
            row("2026-10-26", "999.00", owner = KATHLEEN, type = AccountType.SAVINGS),
        )
        Interest.balanceBefore(KATHLEEN, d("2026-10-25"), rows) shouldBe Money.of("110.00")
        Interest.hasInterestIn(KATHLEEN, YearMonth.of(2026, 10), rows) shouldBe true
        Interest.hasInterestIn(CONNOR, YearMonth.of(2026, 10), rows) shouldBe false
    }

    @Test
    fun `catch-up step runs only on the last Sunday and skips months already done`() {
        Interest.planFor(d("2026-10-18"), emptyList(), DEFAULT_TIERS, null).shouldBeEmpty()
        val rows = listOf(row("2026-10-25", "1.00", owner = KATHLEEN, type = AccountType.SAVINGS, kind = Kind.INTEREST, status = Status.VOID))
        val outcomes = Interest.planFor(d("2026-10-25"), rows, DEFAULT_TIERS, null)
        outcomes.map { it.owner } shouldBe Owner.entries
        outcomes.single { it.owner == KATHLEEN }.shouldBeInstanceOf<InterestOutcome.Skip>().reason shouldBe SkipReason.ALREADY_POSTED
    }
}
