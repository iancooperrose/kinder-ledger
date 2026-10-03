package kinderledger.domain

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class MoneyAndKindTest {

    @ParameterizedTest
    @CsvSource("12.34,true", "-0.01,true", "0.00,true", "1.5,false", "1,false", "1.234,false", "+1.00,false", "1e2,false", "'1,000.00',false", "'',false")
    fun `csv money parsing is strict`(text: String, valid: Boolean) {
        (Money.parseCsv(text) != null) shouldBe valid
    }

    @Test
    fun `rate multiplication rounds half-up to cents (D-15)`() {
        Money.of("4782.36").times(BigDecimal("0.0050")).toString() shouldBe "23.91" // 23.9118
        Money.of("100.50").times(BigDecimal("0.0200")).toString() shouldBe "2.01" // 2.0100
        Money.of("0.25").times(BigDecimal("0.0200")).toString() shouldBe "0.01" // 0.005 -> half-up
    }

    @ParameterizedTest
    @CsvSource(
        "Beginning Balance,1.00,OPENING",
        "Allowance,15.00,ALLOWANCE",
        "Allowance,-8.49,WITHDRAWAL", // R-28
        "Interest (26.82% APR),2.00,INTEREST",
        "HouseBank Interest on Loan,-0.20,WITHDRAWAL",
        "HouseBank Interest (Bad Batch Loan),0.16,DEPOSIT",
        "Audit (reconciliation after data loss),-557.59,ADJUSTMENT",
        "Audit (reconciliation),12.00,ADJUSTMENT",
        "Gift (Driscoll),100.00,DEPOSIT",
        "Expense (Legos),-109.51,WITHDRAWAL",
    )
    fun `kind classification for imported rows (D-50)`(description: String, amount: String, kind: Kind) {
        KindClassifier.classify(description, Money.of(amount)) shouldBe kind
    }

    @Test
    fun `uuid v7 carries the timestamp and correct version and variant`() {
        val at = Instant.parse("2026-10-03T12:00:00Z")
        val id = Uuid7(Clock.fixed(at, ZoneOffset.UTC))()
        id.version() shouldBe 7
        id.variant() shouldBe 2
        (id.mostSignificantBits ushr 16) shouldBe at.toEpochMilli()
    }
}
