package kinderledger.domain

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.maps.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kinderledger.domain.AccountType.SAVINGS
import kinderledger.domain.AccountType.SPENDING
import kinderledger.domain.Owner.CONNOR
import kinderledger.domain.Owner.ELIZABETH
import kinderledger.domain.Owner.KATHLEEN
import kinderledger.domain.csv.CsvLedgerCodec
import kinderledger.domain.csv.LedgerFile
import org.junit.jupiter.api.Test
import java.nio.file.Files

/** Golden tests on the frozen seed export (plan Phase 1, D-56). */
class SeedGoldenTest {

    private val seedText = Files.readString(TestSupport.seed)
    private val v1 = CsvLedgerCodec.read(seedText).shouldBeInstanceOf<LedgerFile.V1>()
    private val v2 = LegacyMigration.migrate(v1.rows, Uuid7())

    @Test
    fun `seed has 3857 rows and is a valid v1 ledger`() {
        v1.rows shouldHaveSize 3857
        LedgerValidator.validateLegacy(v1.rows).shouldBeEmpty()
    }

    @Test
    fun `migration keeps every row, date, amount and balance`() {
        v2 shouldHaveSize v1.rows.size
        v2.zip(v1.rows.map { it.value }).forEach { (new, old) ->
            new.date shouldBe old.date
            new.description shouldBe old.description
            new.amount shouldBe old.amount
            new.balance shouldBe old.balance
            new.owner shouldBe old.owner
            new.type shouldBe old.type
            new.status shouldBe Status.POSTED
            new.rate shouldBe null
        }
        BalanceCalculator.recompute(v2) shouldBe v2
    }

    @Test
    fun `end balances match the export (recommendation 5)`() {
        BalanceCalculator.endBalances(v2) shouldContainExactly mapOf(
            Account(CONNOR, SPENDING) to Money.of("194.46"),
            Account(CONNOR, SAVINGS) to Money.of("6992.64"),
            Account(KATHLEEN, SPENDING) to Money.of("116.42"),
            Account(KATHLEEN, SAVINGS) to Money.of("4782.36"),
            Account(ELIZABETH, SPENDING) to Money.of("116.01"),
            Account(ELIZABETH, SAVINGS) to Money.of("3669.07"),
        )
    }

    @Test
    fun `kind counts follow D-50 including the R-28 exception`() {
        v2.groupingBy { it.kind }.eachCount() shouldContainExactly mapOf(
            Kind.ALLOWANCE to 3024,
            Kind.INTEREST to 439,
            Kind.WITHDRAWAL to 246,
            Kind.DEPOSIT to 137,
            Kind.ADJUSTMENT to 8,
            Kind.OPENING to 3,
        )
        v2.filter { it.description.startsWith("Allowance") && it.kind == Kind.WITHDRAWAL }.map { it.amount.toString() } shouldBe
            listOf("-8.49", "-1.00", "-8.00", "-3.00", "-8.49")
    }

    @Test
    fun `ids are unique UUID v7`() {
        v2.map { it.id }.toSet() shouldHaveSize v2.size
        v2.forEach { it.id.version() shouldBe 7; it.id.variant() shouldBe 2 }
    }

    @Test
    fun `v2 output validates and round-trips byte for byte`() {
        val text = CsvLedgerCodec.write(v2)
        val reread = CsvLedgerCodec.read(text).shouldBeInstanceOf<LedgerFile.V2>()
        LedgerValidator.validate(reread.rows).shouldBeEmpty()
        reread.rows.map { it.value } shouldBe v2
        CsvLedgerCodec.write(reread.rows.map { it.value }) shouldBe text
    }

    @Test
    fun `quoted description and CRLF records survive migration`() {
        val text = CsvLedgerCodec.write(v2)
        text.contains("\"Gift (Arm & Leg Warmers, Candy, Slime)\"") shouldBe true
        text.split("\r\n").size shouldBe 3857 + 2 // header + rows + empty after the final CRLF
    }
}
