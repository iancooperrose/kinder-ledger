package kinderledger.api.allowance

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kinderledger.api.AdjustableClock
import kinderledger.api.ApiClient
import kinderledger.api.ApiHarness
import kinderledger.api.ledger.LedgerOperation
import kinderledger.api.ledger.LedgerRepository
import kinderledger.api.ledger.LedgerWriter
import kinderledger.api.ledger.WriteRequest
import kinderledger.domain.AccountType.SAVINGS
import kinderledger.domain.AccountType.SPENDING
import kinderledger.domain.AllowanceMode
import kinderledger.domain.Kind
import kinderledger.domain.Money
import kinderledger.domain.LedgerRow
import kinderledger.domain.LedgerValidator
import kinderledger.domain.Owner
import kinderledger.domain.Owner.CONNOR
import kinderledger.domain.Owner.ELIZABETH
import kinderledger.domain.Owner.KATHLEEN
import kinderledger.domain.Status
import kinderledger.domain.csv.CsvLedgerCodec
import kinderledger.domain.csv.LedgerFile
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.support.CronExpression
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** Allowance engine, withholding and catch-up (plan §4.3, §4.4, Phase 5 tests). */
class AllowanceCatchUpTest {

    @TempDir
    lateinit var tmp: Path
    private lateinit var data: Path
    private lateinit var ctx: ConfigurableApplicationContext
    private val csv get() = data.resolve("kinder-ledger.csv")
    private val allowance get() = ctx.getBean(AllowanceService::class.java)
    private val clock get() = ctx.getBean(AdjustableClock::class.java)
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

    private fun d(s: String) = LocalDate.parse(s)
    private fun today(date: String) = clock.set(LocalDateTime.parse("${date}T12:00"))
    private fun rows() = ctx.getBean(LedgerRepository::class.java).findAll()
    private fun appAllowance() = rows().filter { it.kind == Kind.ALLOWANCE && it.date > d("2026-09-27") }
    private fun on(owner: Owner, sunday: String) = appAllowance().filter { it.owner == owner && it.date == d(sunday) }
    private fun summary(rs: List<LedgerRow>) = rs.map { "${it.type.label} ${it.amount} ${it.description} ${it.status.code}" }

    @Test
    fun `nothing is due on the seed cutoff date`() {
        allowance.catchUp().rows.shouldBeEmpty()
        ApiHarness.commitCount(data) shouldBe 2
    }

    @Test
    fun `catch-up posts missed Sundays in order with the right amounts, once`() {
        today("2026-10-12")
        val result = allowance.catchUp()
        result.rows shouldHaveSize 12

        appAllowance().map { "${it.date} ${it.owner.nickname} ${it.type.label} ${it.amount}" } shouldContainExactly listOf(
            "2026-10-04 Connor Spending 15.00", "2026-10-04 Connor Savings 15.00",
            "2026-10-04 Kate Spending 6.00", "2026-10-04 Kate Savings 6.00",
            "2026-10-04 Coop Spending 5.50", "2026-10-04 Coop Savings 5.50",
            "2026-10-11 Connor Spending 15.00", "2026-10-11 Connor Savings 15.00",
            "2026-10-11 Kate Spending 13.00", "2026-10-11 Kate Savings 13.00", // 13 on 2026-10-09
            "2026-10-11 Coop Spending 5.50", "2026-10-11 Coop Savings 5.50",
        )
        ApiHarness.commitCount(data) shouldBe 4 // one commit per Sunday
        ApiHarness.lastCommitMessage(data) shouldContain "by system: Allowance 13.00"

        allowance.catchUp().rows.shouldBeEmpty()
        appAllowance() shouldHaveSize 12
        ApiHarness.commitCount(data) shouldBe 4
    }

    @Test
    fun `dry run returns exactly what a real run then posts, and writes nothing`() {
        today("2026-10-12")
        val text = Files.readString(csv)
        val planned = allowance.catchUp(dryRun = true).rows
        Files.readString(csv) shouldBe text
        ApiHarness.commitCount(data) shouldBe 2
        appAllowance().shouldBeEmpty()
        jdbc.sql("select count(*) from audit_event").query(Long::class.java).single() shouldBe 0L

        val posted = allowance.catchUp().rows
        posted shouldBe planned
        appAllowance().map { Triple(it.date, it.account, it.amount) } shouldBe planned.map { Triple(it.sunday, kinderledger.domain.Account(it.owner, it.type), it.amount) }
    }

    @Test
    fun `override set before Sunday is honoured by catch-up (half and none)`() {
        allowance.setOverride("ian", KATHLEEN, d("2026-10-18"), AllowanceMode.HALF, "room not cleaned").changed.shouldBeEmpty()
        allowance.setOverride("ian", KATHLEEN, d("2026-10-25"), AllowanceMode.NONE, "phone after bedtime")
        today("2026-10-26")
        allowance.catchUp()

        summary(on(KATHLEEN, "2026-10-18")) shouldContainExactly listOf("Spending 6.50 Allowance (half – withheld) posted", "Savings 13.00 Allowance posted")
        summary(on(KATHLEEN, "2026-10-25")) shouldContainExactly listOf("Savings 13.00 Allowance posted") // none: no Spending, Savings still paid (D-98)
        on(CONNOR, "2026-10-25") shouldHaveSize 2
        on(ELIZABETH, "2026-10-25") shouldHaveSize 2

        allowance.catchUp().rows.shouldBeEmpty() // the none Sunday counts as handled
    }

    @Test
    fun `changing an override after posting edits, voids or re-posts the Spending row only (D-22, D-98)`() {
        today("2026-10-12")
        allowance.catchUp()

        // full -> half: Spending edited, Savings untouched
        allowance.setOverride("ian", KATHLEEN, d("2026-10-11"), AllowanceMode.HALF, "dishes").changed shouldHaveSize 1
        summary(on(KATHLEEN, "2026-10-11")) shouldContainExactly listOf("Spending 6.50 Allowance (half – withheld) posted", "Savings 13.00 Allowance posted")
        // half -> none: Spending voided, Savings untouched
        allowance.setOverride("ian", KATHLEEN, d("2026-10-11"), AllowanceMode.NONE, "dishes and homework")
        summary(on(KATHLEEN, "2026-10-11")) shouldContainExactly listOf("Spending 6.50 Allowance (half – withheld) void", "Savings 13.00 Allowance posted")
        // none -> half: fresh Spending row posted
        allowance.setOverride("ian", KATHLEEN, d("2026-10-11"), AllowanceMode.HALF, "homework done after all")
        on(KATHLEEN, "2026-10-11").filter { it.isPosted }.map { "${it.type.label} ${it.amount}" } shouldBe listOf("Spending 6.50", "Savings 13.00")
        // half -> full (clear): Spending edited back
        allowance.clearOverride("ian", KATHLEEN, d("2026-10-11"))
        on(KATHLEEN, "2026-10-11").filter { it.isPosted }.map { "${it.amount} ${it.description}" } shouldBe listOf("13.00 Allowance", "13.00 Allowance")
        jdbc.sql("select count(*) from allowance_override").query(Long::class.java).single() shouldBe 0L

        jdbc.sql("select action from audit_event where owner_id = 'kathleen-bouchard' and action like 'override%' order by id").query(String::class.java).list() shouldBe
            listOf("override_set", "override_set", "override_set", "override_cleared")
        jdbc.sql("select action from audit_event where owner_id = 'kathleen-bouchard' and txn_id is not null and username = 'ian' order by id").query(String::class.java).list() shouldBe
            listOf("edit", "void", "create", "edit")

        allowance.catchUp().rows.shouldBeEmpty()
        BalanceCheck.kateSpendingEnd(rows()) shouldBe "135.42" // 116.42 + 6.00 + 13.00
    }

    @Test
    fun `re-saving an override repairs a Savings row that was halved under the old rule (D-98)`() {
        today("2026-10-12")
        allowance.catchUp()
        val writer = ctx.getBean(LedgerWriter::class.java)
        // State as the pre-D-98 engine left it: both rows halved.
        writer.write(WriteRequest("ian", on(KATHLEEN, "2026-10-11").map {
            LedgerOperation.Update(it.id, amount = Money.of("6.50"), description = "Allowance (half – withheld)")
        }))
        allowance.setOverride("ian", KATHLEEN, d("2026-10-11"), AllowanceMode.HALF, "dishes").changed shouldHaveSize 1
        summary(on(KATHLEEN, "2026-10-11")) shouldContainExactly listOf("Spending 6.50 Allowance (half – withheld) posted", "Savings 13.00 Allowance posted")
    }

    @Test
    fun `re-saving an override repairs a Savings row that was voided or is missing (D-98)`() {
        today("2026-10-12")
        allowance.catchUp()
        val writer = ctx.getBean(LedgerWriter::class.java)
        // Voided by the old none rule.
        writer.write(WriteRequest("ian", on(KATHLEEN, "2026-10-11").map { LedgerOperation.Void(it.id) }))
        allowance.setOverride("ian", KATHLEEN, d("2026-10-11"), AllowanceMode.NONE, "phone").changed shouldHaveSize 1
        summary(on(KATHLEEN, "2026-10-11")) shouldContainExactly listOf(
            "Spending 13.00 Allowance void", "Savings 13.00 Allowance void", "Savings 13.00 Allowance posted",
        )
        // Savings voided with Spending already voided: half re-posts both under the new rule.
        allowance.setOverride("ian", KATHLEEN, d("2026-10-11"), AllowanceMode.HALF, "phone again").changed shouldHaveSize 1
        on(KATHLEEN, "2026-10-11").filter { it.isPosted }.sortedBy { it.type }.map { "${it.type.label} ${it.amount} ${it.description}" } shouldBe
            listOf("Spending 6.50 Allowance (half – withheld)", "Savings 13.00 Allowance")
    }

    @Test
    fun `override rules from plan section 4-3`() {
        val api = ApiClient(ctx)
        val ian = api.provisionAll()["ian"]
        fun put(owner: String, sunday: String, mode: String, reason: String = "test reason") =
            api.call("PUT", "/api/v1/children/$owner/overrides/$sunday", ian, mapOf("mode" to mode, "reason" to reason))
        fun typeOf(r: java.net.http.HttpResponse<String>) = api.body(r)["type"].asString()

        put("elizabeth-rose", "2026-10-18", "half").let { it.statusCode() shouldBe 422; typeOf(it) shouldBe "urn:kinder-ledger:override-under-13" }
        put("kathleen-bouchard", "2026-10-04", "half").let { it.statusCode() shouldBe 422; typeOf(it) shouldBe "urn:kinder-ledger:override-under-13" }
        put("connor-bouchard", "2026-09-27", "none").let { it.statusCode() shouldBe 422; typeOf(it) shouldBe "urn:kinder-ledger:override-before-app" }
        put("connor-bouchard", "2032-04-04", "none").let { it.statusCode() shouldBe 422; typeOf(it) shouldBe "urn:kinder-ledger:override-not-payable" }
        put("connor-bouchard", "2026-10-17", "half").statusCode() shouldBe 400 // a Saturday
        put("connor-bouchard", "2026-10-18", "full").statusCode() shouldBe 400
        put("connor-bouchard", "2026-10-18", "half", reason = " ").statusCode() shouldBe 400
        put("nobody", "2026-10-18", "half").statusCode() shouldBe 404
        api.call("DELETE", "/api/v1/children/connor-bouchard/overrides/2026-10-18", ian).statusCode() shouldBe 404

        put("kathleen-bouchard", "2026-10-18", "half", reason = "room not cleaned").let { r ->
            r.statusCode() shouldBe 200
            api.body(r)["override"]["mode"].asString() shouldBe "half"
        }
        api.call("DELETE", "/api/v1/children/kathleen-bouchard/overrides/2026-10-18", ian).statusCode() shouldBe 200
    }

    @Test
    fun `restart mid-gap posts only the missing Sundays`() {
        today("2026-10-12")
        allowance.catchUp()
        ctx.close()

        ctx = ApiHarness.start(data, "ledger.clock.fixed" to "2026-10-26T12:00") // startup catch-up runs
        appAllowance().map { it.date }.distinct() shouldBe listOf(d("2026-10-04"), d("2026-10-11"), d("2026-10-18"), d("2026-10-25"))
        appAllowance() shouldHaveSize 24
        jdbc.sql("select message from system_event where kind = 'job' order by id desc limit 1").query(String::class.java).single() shouldContain "catch-up (startup): posted 12"
    }

    @Test
    fun `startup catch-up can be held for go-live`() {
        ctx.close()
        ctx = ApiHarness.start(data, "ledger.clock.fixed" to "2026-10-26T12:00", "ledger.catch-up-on-start" to false)
        appAllowance().shouldBeEmpty()
    }

    @Test
    fun `a manually voided allowance is not re-posted`() {
        today("2026-10-05")
        allowance.catchUp()
        val connor = on(CONNOR, "2026-10-04").first { it.type == SPENDING }
        ctx.getBean(LedgerWriter::class.java).write(WriteRequest("ian", listOf(LedgerOperation.Void(connor.id))))
        allowance.catchUp().rows.shouldBeEmpty()
        on(CONNOR, "2026-10-04").map { it.type to it.status } shouldBe listOf(SPENDING to Status.VOID, SAVINGS to Status.POSTED)
    }

    @Test
    fun `schedule shows posted, planned and withheld Sundays within scope`() {
        today("2026-10-12")
        allowance.catchUp()
        allowance.setOverride("ian", KATHLEEN, d("2026-10-18"), AllowanceMode.HALF, "room not cleaned")
        val api = ApiClient(ctx)
        val tokens = api.provisionAll()

        val kate = api.body(api.get("/api/v1/children/kathleen-bouchard/schedule?past=2&next=2", tokens["kate"]))
        kate.values().map { "${it["sunday"].asString()} ${it["age"].asInt()} ${it["mode"].asString()} ${it["posted"].asBoolean()} ${it["spending"].asString()} ${it["canWithhold"].asBoolean()}" } shouldBe listOf(
            "2026-10-04 12 full true 6.00 false",
            "2026-10-11 13 full true 13.00 true",
            "2026-10-18 13 half false 6.50 true",
            "2026-10-25 13 full false 13.00 true",
        )
        kate.values().toList()[2]["reason"].asString() shouldBe "room not cleaned"
        api.get("/api/v1/children/kathleen-bouchard/schedule", tokens["connor"]).statusCode() shouldBe 404
        api.get("/api/v1/children/kathleen-bouchard/schedule", tokens["aimee"]).statusCode() shouldBe 200
    }

    @Test
    fun `catch-up endpoint supports dry run and is admin only`() {
        today("2026-10-05")
        val api = ApiClient(ctx)
        val tokens = api.provisionAll()
        val dry = api.call("POST", "/api/v1/jobs/catch-up?dryRun=true", tokens["ian"])
        dry.statusCode() shouldBe 200
        api.body(dry)["count"].asInt() shouldBe 6
        appAllowance().shouldBeEmpty()
        api.call("POST", "/api/v1/jobs/catch-up", tokens["aimee"]).statusCode() shouldBe 403
        api.body(api.call("POST", "/api/v1/jobs/catch-up", tokens["ian"]))["count"].asInt() shouldBe 6
        appAllowance() shouldHaveSize 6
    }

    @Test
    fun `scheduler fires Sunday 00 05 and hourly in New York time`() {
        val zone = ZoneId.of("America/New_York")
        val from = LocalDateTime.parse("2026-10-03T12:00").atZone(zone)
        CronExpression.parse(AllowanceSchedule.SUNDAY_CRON).next(from)!!.toLocalDateTime() shouldBe LocalDateTime.parse("2026-10-04T00:05")
        CronExpression.parse(AllowanceSchedule.HOURLY_CRON).next(from)!!.toLocalDateTime() shouldBe LocalDateTime.parse("2026-10-03T12:17")
    }
}

private object BalanceCheck {
    fun kateSpendingEnd(rows: List<LedgerRow>) =
        rows.filter { it.owner == KATHLEEN && it.type == SPENDING && it.isPosted }.map { it.amount }.reduce { a, b -> a + b }.toString()
}
