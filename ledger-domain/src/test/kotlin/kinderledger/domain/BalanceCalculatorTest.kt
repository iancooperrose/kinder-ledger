package kinderledger.domain

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.maps.shouldContainExactly
import io.kotest.matchers.shouldBe
import kinderledger.domain.TestSupport.row
import org.junit.jupiter.api.Test

class BalanceCalculatorTest {

    @Test
    fun `balances run per owner and account`() {
        val rows = BalanceCalculator.recompute(
            listOf(
                row("2026-01-04", "10.00"),
                row("2026-01-04", "5.00", type = AccountType.SAVINGS),
                row("2026-01-04", "7.00", owner = Owner.KATHLEEN),
                row("2026-01-05", "-3.00"),
            ),
        )
        rows.map { it.balance.toString() } shouldBe listOf("10.00", "5.00", "7.00", "7.00")
    }

    @Test
    fun `void rows are excluded and carry the previous balance (D-45)`() {
        val rows = BalanceCalculator.recompute(
            listOf(
                row("2026-01-04", "10.00"),
                row("2026-01-05", "-50.00", status = Status.VOID),
                row("2026-01-06", "-2.00"),
            ),
        )
        rows.map { it.balance.toString() } shouldBe listOf("10.00", "10.00", "8.00")
        BalanceCalculator.endBalances(rows) shouldContainExactly mapOf(Account(Owner.CONNOR, AccountType.SPENDING) to Money.of("8.00"))
        LedgerValidator.validate(rows.mapIndexed { i, r -> Located(i + 2, r) }).shouldBeEmpty()
    }

    @Test
    fun `void row with a wrong balance fails validation`() {
        val rows = listOf(row("2026-01-04", "10.00", balance = "10.00"), row("2026-01-05", "-50.00", status = Status.VOID, balance = "-40.00"))
        LedgerValidator.validate(rows.mapIndexed { i, r -> Located(i + 2, r) }).single().rule shouldBe "balance"
    }

    @Test
    fun `stable sort keeps insertion order for equal keys`() {
        val allowance = row("2026-01-25", "6.00", type = AccountType.SAVINGS, kind = Kind.ALLOWANCE)
        val interest = row("2026-01-25", "20.00", type = AccountType.SAVINGS, kind = Kind.INTEREST)
        val spending = row("2026-01-25", "6.00", kind = Kind.ALLOWANCE)
        LedgerOrdering.sort(listOf(allowance, interest, spending)) shouldBe listOf(spending, allowance, interest)
    }
}
