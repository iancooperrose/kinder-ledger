package kinderledger.domain

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kinderledger.domain.TestSupport.V2_HEADER
import kinderledger.domain.csv.CsvLedgerCodec
import kinderledger.domain.csv.LedgerFile
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

class CsvLedgerCodecTest {

    private val id1 = "0190a000-0000-7000-8000-000000000001"
    private val id2 = "0190a000-0000-7000-8000-000000000002"
    private val good1 = "$id1,2026-01-04,Allowance,15.00,15.00,Connor Bouchard,Spending,allowance,,posted\r\n"
    private val good2 = "$id2,2026-01-05,Expense (Lego),-5.00,10.00,Connor Bouchard,Spending,withdrawal,,posted\r\n"

    private fun read(vararg lines: String) = CsvLedgerCodec.read(V2_HEADER + lines.joinToString(""))
    private fun errorsOf(vararg lines: String): List<LedgerError> =
        try {
            LedgerValidator.validate(read(*lines).shouldBeInstanceOf<LedgerFile.V2>().rows)
        } catch (e: LedgerFormatException) {
            e.errors
        }

    @Test
    fun `valid v2 file has no errors`() {
        errorsOf(good1, good2).shouldBeEmpty()
    }

    @Test
    fun `quotes, commas and line breaks round-trip`() {
        val row = TestSupport.row("2026-01-04", "-1.00", description = "Gift (\"big\", red)\r\nsecond line", balance = "-1.00")
        val text = CsvLedgerCodec.write(listOf(row))
        text shouldContain "\"Gift (\"\"big\"\", red)\r\nsecond line\""
        CsvLedgerCodec.read(text).shouldBeInstanceOf<LedgerFile.V2>().rows.single().value shouldBe row
    }

    @Test
    fun `line numbers count physical lines, including embedded line breaks`() {
        val multi = "$id1,2026-01-04,\"two\r\nlines\",15.00,15.00,Connor Bouchard,Spending,allowance,,posted\r\n"
        val bad = "$id2,2026-01-05,x,1.5,16.50,Connor Bouchard,Spending,deposit,,posted\r\n"
        errorsOf(multi, bad).map { it.line } shouldContainExactly listOf(4)
    }

    @Test
    fun `wrong header is rejected on line 1`() {
        val e = shouldThrow<LedgerFormatException> { CsvLedgerCodec.read("id,date,description\r\n") }
        e.errors.single().let { it.line shouldBe 1; it.rule shouldBe "header" }
    }

    @Test
    fun `empty file is rejected`() {
        shouldThrow<LedgerFormatException> { CsvLedgerCodec.read("") }.errors.single().rule shouldBe "header"
    }

    @ParameterizedTest(name = "{0} on line {2}")
    @MethodSource("badFiles")
    fun `each broken rule is reported with its line`(rule: String, lines: List<String>, line: Int) {
        errorsOf(*lines.toTypedArray()).map { it.rule to it.line } shouldContainExactly listOf(rule to line)
    }

    @Test
    fun `all bad fields are reported, not just the first`() {
        val e = shouldThrow<LedgerFormatException> {
            read(good1.replace("15.00,15.00", "15,15.00"), good2.replace("2026-01-05", "2026-13-05"))
        }
        e.errors.map { it.rule to it.line } shouldContainExactly listOf("amount" to 2, "date" to 3)
        e.message shouldContain "line 2 [amount]"
    }

    @Test
    fun `malformed quoting is reported`() {
        shouldThrow<LedgerFormatException> { read("$id1,2026-01-04,\"open,15.00\r\n") }.errors.single().rule shouldBe "csv"
        shouldThrow<LedgerFormatException> { read("$id1,2026-01-04,\"a\"b,15.00\r\n") }.errors.single().rule shouldBe "csv"
    }

    companion object {
        private const val A = "0190a000-0000-7000-8000-00000000000a"
        private const val B = "0190a000-0000-7000-8000-00000000000b"
        private fun line(id: String = A, date: String = "2026-01-04", amount: String = "15.00", balance: String = "15.00", kind: String = "deposit", rate: String = "", status: String = "posted", owner: String = "Connor Bouchard", type: String = "Spending") =
            "$id,$date,Test,$amount,$balance,$owner,$type,$kind,$rate,$status\r\n"

        @JvmStatic
        fun badFiles(): List<Arguments> = listOf(
            Arguments.of("id", listOf(line(id = "not-a-uuid")), 2),
            Arguments.of("id", listOf(line(), line(date = "2026-01-05", balance = "30.00")), 3), // duplicate id
            Arguments.of("kind", listOf(line(kind = "gift")), 2),
            Arguments.of("status", listOf(line(status = "deleted")), 2),
            Arguments.of("amount", listOf(line(amount = "1.5")), 2),
            Arguments.of("balance", listOf(line(balance = "15")), 2),
            Arguments.of("rate", listOf(line(rate = "2%")), 2),
            Arguments.of("owner", listOf(line(owner = "Connor")), 2),
            Arguments.of("type", listOf(line(type = "Gift")), 2),
            Arguments.of("date", listOf(line(date = "4/2/2026")), 2),
            Arguments.of("columns", listOf("$A,2026-01-04,Test\r\n"), 2),
            Arguments.of("order", listOf(line(date = "2026-01-05"), line(id = B, date = "2026-01-04", balance = "30.00")), 3),
            Arguments.of("order", listOf(line(type = "Savings"), line(id = B, type = "Spending")), 3), // Spending before Savings
            Arguments.of("balance", listOf(line(), line(id = B, date = "2026-01-05", balance = "31.00")), 3),
        )
    }
}
