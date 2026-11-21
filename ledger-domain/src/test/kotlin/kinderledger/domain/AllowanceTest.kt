package kinderledger.domain

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import kinderledger.domain.AccountType.SAVINGS
import kinderledger.domain.AccountType.SPENDING
import kinderledger.domain.AllowanceMode.FULL
import kinderledger.domain.AllowanceMode.HALF
import kinderledger.domain.AllowanceMode.NONE
import kinderledger.domain.Owner.CONNOR
import kinderledger.domain.Owner.ELIZABETH
import kinderledger.domain.Owner.KATHLEEN
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.time.LocalDate

/** Allowance rules (plan §4.3, Phase 5). */
class AllowanceTest {

    private fun d(s: String) = LocalDate.parse(s)

    @ParameterizedTest(name = "{0} on {1}: age {2}, {3} per account")
    @CsvSource(
        // plan §4.3 samples
        "CONNOR,2026-10-04,15,15.00",
        "KATHLEEN,2026-10-04,12,6.00",
        "ELIZABETH,2026-10-04,11,5.50",
        "KATHLEEN,2026-10-11,13,13.00", // 13 on 2026-10-09
        // Elizabeth turns 13 on 2028-09-01
        "ELIZABETH,2028-08-27,12,6.00",
        "ELIZABETH,2028-09-03,13,13.00",
        // calendar birthday, not days/365 (R-05): Kate is still 12 on the Sunday before her birthday
        "KATHLEEN,2026-10-04,12,6.00",
        "CONNOR,2032-03-28,20,20.00",
    )
    fun `full allowance by calendar age`(owner: Owner, sunday: String, age: Int, amount: String) {
        Allowance.ageOn(owner, d(sunday)) shouldBe age
        Allowance.plan(owner, d(sunday)).map { it.type to it.amount.toString() } shouldBe listOf(SPENDING to amount, SAVINGS to amount)
        Allowance.plan(owner, d(sunday)).map { it.description }.toSet() shouldBe setOf("Allowance")
    }

    @ParameterizedTest(name = "{0}: last paid {1}, not paid {2}")
    @CsvSource("CONNOR,2032-03-28,2032-04-04", "KATHLEEN,2034-10-08,2034-10-15", "ELIZABETH,2036-08-31,2036-09-07")
    fun `allowance stops at the 21st birthday (D-20)`(owner: Owner, last: String, first: String) {
        Allowance.isPayable(owner, d(last)) shouldBe true
        Allowance.isPayable(owner, d(first)) shouldBe false
        Allowance.plan(owner, d(first)).shouldBeEmpty()
    }

    @Test
    fun `only Sundays are payable`() {
        Allowance.isPayable(CONNOR, d("2026-10-03")) shouldBe false
    }

    @Test
    fun `withholding at 13+ hits Spending only (D-22, D-98)`() {
        Allowance.plan(KATHLEEN, d("2026-10-18"), HALF).map { Triple(it.type, it.amount.toString(), it.description) } shouldBe
            listOf(Triple(SPENDING, "6.50", "Allowance (half – withheld)"), Triple(SAVINGS, "13.00", "Allowance"))
        Allowance.plan(KATHLEEN, d("2026-10-18"), NONE).map { Triple(it.type, it.amount.toString(), it.description) } shouldBe
            listOf(Triple(SAVINGS, "13.00", "Allowance"))
        Allowance.plan(CONNOR, d("2026-10-04"), HALF).map { it.type to it.amount.toString() } shouldBe
            listOf(SPENDING to "7.50", SAVINGS to "15.00")
    }

    @Test
    fun `withholding is ignored under 13`() {
        Allowance.canWithhold(KATHLEEN, d("2026-10-04")) shouldBe false
        Allowance.canWithhold(KATHLEEN, d("2026-10-11")) shouldBe true
        Allowance.canWithhold(ELIZABETH, d("2026-10-18")) shouldBe false
        Allowance.plan(ELIZABETH, d("2026-10-18"), NONE).map { it.amount.toString() } shouldBe listOf("5.50", "5.50")
        Allowance.effectiveMode(ELIZABETH, d("2026-10-18"), HALF) shouldBe FULL
    }

    @Test
    fun `catch-up Sundays are strictly after the cutoff and up to today`() {
        CatchUpPlanner.sundays(d("2026-09-27"), d("2026-10-03")).shouldBeEmpty()
        CatchUpPlanner.sundays(d("2026-09-27"), d("2026-10-04")) shouldBe listOf(d("2026-10-04"))
        CatchUpPlanner.sundays(d("2026-09-27"), d("2026-10-12")) shouldBe listOf(d("2026-10-04"), d("2026-10-11"))
        CatchUpPlanner.sundays(d("2026-09-30"), d("2026-10-11")) shouldBe listOf(d("2026-10-04"), d("2026-10-11"))
    }

    @Test
    fun `catch-up plan posts six rows, skips existing accounts and withholds only Spending under none (D-98)`() {
        val sunday = d("2026-10-18")
        CatchUpPlanner.plan(sunday, emptySet(), emptyMap()) shouldHaveSize 6
        CatchUpPlanner.plan(sunday, setOf(Account(CONNOR, SPENDING)), emptyMap()).map { it.owner to it.type } shouldBe
            listOf(CONNOR to SAVINGS, KATHLEEN to SPENDING, KATHLEEN to SAVINGS, ELIZABETH to SPENDING, ELIZABETH to SAVINGS)
        CatchUpPlanner.plan(sunday, emptySet(), mapOf(KATHLEEN to NONE)).map { it.owner to it.type } shouldBe
            listOf(CONNOR to SPENDING, CONNOR to SAVINGS, KATHLEEN to SAVINGS, ELIZABETH to SPENDING, ELIZABETH to SAVINGS)
    }

    @Test
    fun `catch-up across Connor's 21st birthday stops paying him and keeps paying the others`() {
        val sundays = CatchUpPlanner.sundays(d("2032-03-20"), d("2032-04-12"))
        sundays shouldBe listOf(d("2032-03-21"), d("2032-03-28"), d("2032-04-04"), d("2032-04-11"))
        val rows = sundays.flatMap { CatchUpPlanner.plan(it, emptySet(), emptyMap()) }
        rows.filter { it.owner == CONNOR }.map { it.sunday }.toSet() shouldBe setOf(d("2032-03-21"), d("2032-03-28"))
        rows.filter { it.owner == KATHLEEN } shouldHaveSize 8
        rows.filter { it.owner == ELIZABETH } shouldHaveSize 8
    }
}
