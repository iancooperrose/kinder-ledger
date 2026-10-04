package kinderledger.api.interest

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kinderledger.api.AdjustableClock
import kinderledger.api.ApiClient
import kinderledger.api.ApiHarness
import kinderledger.api.allowance.AllowanceService
import kinderledger.api.ledger.LedgerOperation
import kinderledger.api.ledger.LedgerRepository
import kinderledger.api.ledger.LedgerWarning
import kinderledger.api.ledger.LedgerWriter
import kinderledger.api.ledger.NewEntry
import kinderledger.api.ledger.WriteRequest
import kinderledger.domain.AccountType.SAVINGS
import kinderledger.domain.Interest
import kinderledger.domain.Kind
import kinderledger.domain.LedgerValidator
import kinderledger.domain.Money
import kinderledger.domain.Owner
import kinderledger.domain.Owner.CONNOR
import kinderledger.domain.Owner.ELIZABETH
import kinderledger.domain.Owner.KATHLEEN
import kinderledger.domain.csv.CsvLedgerCodec
import kinderledger.domain.csv.LedgerFile
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.jdbc.core.simple.JdbcClient
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate
import java.time.LocalDateTime

/** Savings interest in catch-up, manual posting, and settings (plan §4.5, §4.6, Phase 6 tests). */
class InterestCatchUpTest {

    @TempDir
    lateinit var tmp: Path
    private lateinit var data: Path
    private lateinit var ctx: ConfigurableApplicationContext
    private val csv get() = data.resolve("kinder-ledger.csv")
    private val allowance get() = ctx.getBean(AllowanceService::class.java)
    private val writer get() = ctx.getBean(LedgerWriter::class.java)
    private val jdbc get() = ctx.getBean(JdbcClient::class.java)

    @BeforeEach
    fun start() {
        ApiHarness.resetDatabase()
        data = ApiHarness.createDataRepo(tmp.resolve("data"))
        ctx = ApiHarness.start(data)
    }

    @AfterEach
    fun parityAndStop() {
        try {
            val file = CsvLedgerCodec.read(Files.readString(csv)).shouldBeInstanceOf<LedgerFile.V2>()
            LedgerValidator.validate(file.rows).shouldBeEmpty()
            rows() shouldBe file.rows.map { it.value }
        } finally {
            ctx.close()
        }
    }

    private val oct25 = LocalDate.parse("2026-10-25")
    private fun today(date: String) = ctx.getBean(AdjustableClock::class.java).set(LocalDateTime.parse("${date}T12:00"))
    private fun rows() = ctx.getBean(LedgerRepository::class.java).findAll()
    private fun appInterest() = rows().filter { it.kind == Kind.INTEREST && it.date > LocalDate.parse("2026-09-27") }
    private fun interestOf(owner: Owner) = appInterest().filter { it.owner == owner }
    private fun savings(owner: Owner, amount: String, date: String = "2026-10-20") =
        writer.write(WriteRequest("ian", listOf(LedgerOperation.Insert(NewEntry(LocalDate.parse(date), "Test", Money.of(amount), owner, SAVINGS, if (amount.startsWith("-")) Kind.WITHDRAWAL else Kind.DEPOSIT))), acknowledgeNegativeBalance = true))

    @Test
    fun `October interest posts after the last Sunday's allowance, rate and label from the same balance`() {
        today("2026-10-26")
        val result = allowance.catchUp()
        result.rows shouldHaveSize 24
        result.interest.map { "${it.owner.nickname} ${it.balance} ${it.rate} ${it.amount} ${it.label}" } shouldContainExactly listOf(
            "Connor 7052.64 0.0025 17.63 Interest (3.04% APR)",
            "Kate 4827.36 0.0050 24.14 Interest (6.17% APR)",
            "Coop 3691.07 0.0050 18.46 Interest (6.17% APR)",
        )

        val all = rows()
        for (owner in Owner.entries) {
            val row = interestOf(owner).single()
            row.date shouldBe oct25
            val rate = row.rate!!
            rate.scale() shouldBe 4
            // The amount is the pre-interest balance from the ledger itself, times the stored rate.
            row.amount shouldBe Interest.balanceBefore(owner, oct25, all).times(rate)
            // Same-day order: that Sunday's allowance, then interest.
            val day = all.filter { it.owner == owner && it.type == SAVINGS && it.date == oct25 }
            day.map { it.kind } shouldBe listOf(Kind.ALLOWANCE, Kind.INTEREST)
        }
        Files.readString(csv) shouldContain ",2026-10-25,Interest (6.17% APR),24.14,4851.50,Kathleen Bouchard,Savings,interest,0.0050,posted"
        ApiHarness.commitCount(data) shouldBe 2 + 4 + 1 // seed + migration, 4 allowance Sundays, 1 interest
        ApiHarness.lastCommitMessage(data) shouldContain "by system: Interest (3.04% APR) 17.63"

        allowance.catchUp().interest.shouldBeEmpty()
        appInterest() shouldHaveSize 3
    }

    @Test
    fun `dry run shows the interest a real run then posts, counting the allowance it would post first`() {
        today("2026-10-26")
        val text = Files.readString(csv)
        val dry = allowance.catchUp(dryRun = true)
        Files.readString(csv) shouldBe text
        appInterest().shouldBeEmpty()
        dry.interest shouldBe allowance.catchUp().interest
    }

    @Test
    fun `market tier waits for a rate, then the next catch-up posts it (D-23)`() {
        savings(CONNOR, "3000.00") // 7052.64 + 3000 = 10052.64 by 2026-10-25
        today("2026-10-26")
        val first = allowance.catchUp()
        first.interest.map { it.owner } shouldBe listOf(KATHLEEN, ELIZABETH)
        first.interestWarnings.single().owner shouldBe CONNOR
        jdbc.sql("select message from system_event where kind = 'interest' and outcome = 'warning'").query(String::class.java).single() shouldContain "no market rate is set"

        val api = ApiClient(ctx)
        val ian = api.provisionAll().getValue("ian")
        api.call("PUT", "/api/v1/settings/interest", ian, mapOf("marketMonthlyRate" to "0.0030")).statusCode() shouldBe 200
        val second = allowance.catchUp()
        second.rows.shouldBeEmpty()
        second.interest.map { "${it.owner.nickname} ${it.balance} ${it.rate} ${it.amount} ${it.label}" } shouldContainExactly
            listOf("Connor 10052.64 0.0030 30.16 Interest (Market APR)") // 30.15792
    }

    @Test
    fun `no interest on a negative balance (D-24)`() {
        savings(ELIZABETH, "-4000.00")
        today("2026-10-26")
        allowance.catchUp().interest.map { it.owner } shouldBe listOf(CONNOR, KATHLEEN)
        interestOf(ELIZABETH).shouldBeEmpty()
    }

    @Test
    fun `manual post refuses an existing month unless replace, which voids and re-posts at today's balance`() {
        today("2026-10-26")
        allowance.catchUp()
        val original = interestOf(KATHLEEN).single()

        // A back-dated Savings deposit warns that posted interest isn't recomputed (D-48).
        savings(KATHLEEN, "100.00").warnings.single().shouldBeInstanceOf<LedgerWarning.InterestNotRecomputed>().id shouldBe original.id

        val api = ApiClient(ctx)
        val ian = api.provisionAll().getValue("ian")
        fun post(owner: String, month: String, replace: Boolean = false) =
            api.call("POST", "/api/v1/interest/postings", ian, mapOf("owner" to owner, "month" to month, "replace" to replace))
        fun typeOf(r: java.net.http.HttpResponse<String>) = api.body(r)["type"].asString()

        post("kathleen-bouchard", "2026-10").let { it.statusCode() shouldBe 422; typeOf(it) shouldBe "urn:kinder-ledger:interest-exists" }
        post("kathleen-bouchard", "2026-11").let { it.statusCode() shouldBe 422; typeOf(it) shouldBe "urn:kinder-ledger:interest-not-due" }
        post("kathleen-bouchard", "2026-09", replace = true).let { it.statusCode() shouldBe 422; typeOf(it) shouldBe "urn:kinder-ledger:interest-before-app" }
        post("kathleen-bouchard", "October").statusCode() shouldBe 400
        post("nobody", "2026-10").statusCode() shouldBe 404

        val replaced = post("kathleen-bouchard", "2026-10", replace = true)
        replaced.statusCode() shouldBe 200
        val k = interestOf(KATHLEEN)
        k.map { "${it.amount} ${it.status.code}" } shouldContainExactly listOf("24.14 void", "24.64 posted") // (4827.36 + 100) x 0.5%
        api.body(replaced)["transactions"].values().map { it["status"].asString() }.toSet() shouldBe setOf("void", "posted")

        // A voided month still counts as done for catch-up (D-64): nothing is re-posted.
        allowance.catchUp().interest.shouldBeEmpty()
    }

    @Test
    fun `interest settings are validated, audited and admin only`() {
        val api = ApiClient(ctx)
        val tokens = api.provisionAll()
        val ian = tokens.getValue("ian")
        val got = api.body(api.get("/api/v1/settings/interest", ian))
        got["tiers"].values().map { "${it["minBalance"].asString()} ${it["monthlyRate"]?.takeIf { n -> !n.isNull }?.asString()}" } shouldBe listOf(
            "0.00 0.0200", "1000.00 0.0150", "2000.00 0.0100", "3000.00 0.0050", "5000.00 0.0025", "10000.00 null",
        )
        got["marketMonthlyRate"].isNull shouldBe true

        fun put(rate: Any?) = api.call("PUT", "/api/v1/settings/interest", ian, mapOf("marketMonthlyRate" to rate))
        put("0.5").statusCode() shouldBe 400
        put("0.00305").statusCode() shouldBe 400
        put("-0.0010").statusCode() shouldBe 400
        put("abc").statusCode() shouldBe 400
        api.body(put("0.003"))["marketMonthlyRate"].asString() shouldBe "0.0030"
        api.body(put(null))["marketMonthlyRate"].isNull shouldBe true
        jdbc.sql("select after->>'marketMonthlyRate' from audit_event where action = 'setting_market_rate' order by id").query { rs, _ -> rs.getString(1) }.list() shouldBe listOf("0.0030", null)

        api.get("/api/v1/settings/interest", tokens["aimee"]).statusCode() shouldBe 403
        api.call("PUT", "/api/v1/settings/interest", tokens["connor"], mapOf("marketMonthlyRate" to "0.0030")).statusCode() shouldBe 403
    }

    @Test
    fun `catch-up endpoint reports interest and warnings`() {
        today("2026-10-26")
        val api = ApiClient(ctx)
        val ian = api.provisionAll().getValue("ian")
        val body = api.body(api.call("POST", "/api/v1/jobs/catch-up?dryRun=true", ian))
        body["interest"].values().map { it["amount"].asString() } shouldBe listOf("17.63", "24.14", "18.46")
        body["interestWarnings"].values().toList().shouldBeEmpty()
    }

}
