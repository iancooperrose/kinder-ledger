package kinderledger.api.ledger

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.maps.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import io.kotest.matchers.types.shouldBeInstanceOf
import kinderledger.api.ApiHarness
import kinderledger.domain.Account
import kinderledger.domain.AccountType.SAVINGS
import kinderledger.domain.AccountType.SPENDING
import kinderledger.domain.BalanceCalculator
import kinderledger.domain.Money
import kinderledger.domain.Owner.CONNOR
import kinderledger.domain.Owner.ELIZABETH
import kinderledger.domain.Owner.KATHLEEN
import kinderledger.domain.csv.CsvLedgerCodec
import kinderledger.domain.csv.LedgerFile
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.jdbc.core.simple.JdbcClient
import java.nio.file.Files
import java.nio.file.Path

/** Startup load (plan §4.1, Phase 2 tests). Each test restarts the real API. */
class LedgerLoadTest {

    @TempDir
    lateinit var tmp: Path
    private lateinit var data: Path
    private val csv get() = data.resolve("kinder-ledger.csv")

    @BeforeEach
    fun setUp() {
        ApiHarness.resetDatabase()
        data = ApiHarness.createDataRepo(tmp.resolve("data"))
    }

    private fun ConfigurableApplicationContext.dbRows() = getBean(LedgerRepository::class.java).findAll()
    private fun ConfigurableApplicationContext.jdbc() = getBean(JdbcClient::class.java)
    private fun csvRows() = CsvLedgerCodec.read(Files.readString(csv)).shouldBeInstanceOf<LedgerFile.V2>().rows.map { it.value }
    private fun readiness(ctx: ConfigurableApplicationContext) = ApiHarness.get(ctx, "/actuator/health/readiness")

    @Test
    fun `first start migrates the v1 seed to v2, commits once, and loads 3857 rows`() {
        ApiHarness.withApi(data) { ctx ->
            Files.readString(csv) shouldStartWith "id,date,description,amount,balance,owner,type,kind,rate,status\r\n"
            ApiHarness.commitCount(data) shouldBe 2
            ApiHarness.lastCommitMessage(data) shouldBe "migrate ledger to csv v2 (3857 rows)"
            ApiHarness.isClean(data) shouldBe true

            val rows = ctx.dbRows()
            rows.size shouldBe 3857
            rows shouldBe csvRows() // parity: DB equals the source of truth
            BalanceCalculator.endBalances(rows) shouldContainExactly mapOf(
                Account(CONNOR, SPENDING) to Money.of("194.46"),
                Account(CONNOR, SAVINGS) to Money.of("6992.64"),
                Account(KATHLEEN, SPENDING) to Money.of("116.42"),
                Account(KATHLEEN, SAVINGS) to Money.of("4782.36"),
                Account(ELIZABETH, SPENDING) to Money.of("116.01"),
                Account(ELIZABETH, SAVINGS) to Money.of("3669.07"),
            )

            val ready = readiness(ctx)
            ready.statusCode() shouldBe 200
            ready.body() shouldContain "\"rows\":3857"
            ctx.jdbc().sql("select outcome from system_event where kind = 'load'").query(String::class.java).list() shouldContainExactly listOf("ok")
        }
    }

    @Test
    fun `second start makes no new commit and keeps the same ids`() {
        val firstIds = ApiHarness.withApi(data) { ctx -> ctx.dbRows().map { it.id } }
        val fileAfterFirst = Files.readString(csv)

        ApiHarness.withApi(data) { ctx ->
            ApiHarness.commitCount(data) shouldBe 2
            Files.readString(csv) shouldBe fileAfterFirst
            ctx.dbRows().map { it.id } shouldBe firstIds
            ctx.dbRows() shouldBe csvRows()
        }
    }

    @Test
    fun `corrupt CSV keeps readiness DOWN with the line number and leaves the database as it was`() {
        val loaded = ApiHarness.withApi(data) { ctx -> ctx.dbRows() }

        // Break the balance on data line 101 (physical line 102).
        val lines = Files.readString(csv).split("\r\n").toMutableList()
        val fields = lines[101].split(",").toMutableList()
        fields[4] = "999999.99"
        lines[101] = fields.joinToString(",")
        Files.writeString(csv, lines.joinToString("\r\n"))

        ApiHarness.withApi(data) { ctx ->
            val ready = readiness(ctx)
            ready.statusCode() shouldBe 503
            ready.body() shouldContain "ledger CSV is invalid"
            ready.body() shouldContain "line 102 [balance]"
            ctx.dbRows() shouldBe loaded
            ctx.jdbc().sql("select outcome from system_event where kind = 'load' order by id").query(String::class.java).list() shouldContainExactly listOf("ok", "failed")
        }
    }

    @Test
    fun `non-ledger tables survive a reload`() {
        ApiHarness.withApi(data) { ctx ->
            ctx.jdbc().sql("insert into allowance_override (owner_id, sunday, mode, reason, created_by) values ('kathleen-bouchard', date '2026-10-18', 'half', 'room not cleaned', 'ian')").update()
            ctx.jdbc().sql("insert into audit_event (username, action, owner_id) values ('ian', 'override_set', 'kathleen-bouchard')").update()
            ctx.jdbc().sql("update setting set value = '0.0030' where key = 'market_monthly_rate'").update()
        }
        ApiHarness.withApi(data) { ctx ->
            ctx.jdbc().sql("select reason from allowance_override").query(String::class.java).single() shouldBe "room not cleaned"
            ctx.jdbc().sql("select count(*) from audit_event").query(Long::class.java).single() shouldBe 1L
            ctx.jdbc().sql("select value from setting where key = 'market_monthly_rate'").query(String::class.java).single() shouldBe "0.0030"
            ctx.jdbc().sql("select count(*) from app_user").query(Long::class.java).single() shouldBe 11L
        }
    }

    @Test
    fun `a hand edit to the CSV is picked up on restart (R-22)`() {
        ApiHarness.withApi(data) { }
        Files.writeString(csv, Files.readString(csv).replaceFirst(",Beginning Balance,", ",Beginning Balance (opened by hand),"))

        ApiHarness.withApi(data) { ctx ->
            readiness(ctx).statusCode() shouldBe 200
            ctx.dbRows().first().description shouldBe "Beginning Balance (opened by hand)"
        }
    }

    @Test
    fun `missing ledger file keeps readiness DOWN`() {
        Files.delete(csv)
        ApiHarness.withApi(data) { ctx ->
            readiness(ctx).let { it.statusCode() shouldBe 503; it.body() shouldContain "ledger file not found" }
        }
    }

    @Test
    fun `data dir that isn't a git repo is refused before the seed is touched`() {
        val plain = Files.createDirectories(tmp.resolve("plain"))
        Files.copy(ApiHarness.seed, plain.resolve("kinder-ledger.csv"))
        ApiHarness.withApi(plain) { ctx ->
            readiness(ctx).let { it.statusCode() shouldBe 503; it.body() shouldContain "not a git repo" }
        }
        Files.mismatch(plain.resolve("kinder-ledger.csv"), ApiHarness.seed) shouldBe -1L
    }

    @Test
    fun `invalid v1 seed is not migrated or committed`() {
        Files.writeString(csv, Files.readString(csv).replaceFirst("2012-04-15,Allowance,1.00,2.00", "2012-04-15,Allowance,1.00,2.50"))
        ApiHarness.withApi(data) { ctx ->
            readiness(ctx).let { it.statusCode() shouldBe 503; it.body() shouldContain "[balance]" }
            ctx.dbRows().size shouldBe 0
        }
        ApiHarness.commitCount(data) shouldBe 1
        Files.readString(csv) shouldStartWith "date,description,amount,balance,owner,type\r\n"
    }
}
