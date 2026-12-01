package kinderledger.api.web

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import io.kotest.matchers.types.shouldBeInstanceOf
import kinderledger.api.AdjustableClock
import kinderledger.api.ApiClient
import kinderledger.api.ApiHarness
import kinderledger.api.allowance.AllowanceService
import kinderledger.api.ledger.LedgerRepository
import kinderledger.domain.LedgerValidator
import kinderledger.domain.Owner
import kinderledger.domain.csv.CsvLedgerCodec
import kinderledger.domain.csv.LedgerFile
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.jdbc.core.simple.JdbcClient
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime

/** Remaining admin API over HTTP (plan Phase 7 tests). */
class AdminApiTest {

    @TempDir
    lateinit var tmp: Path
    private lateinit var data: Path
    private lateinit var ctx: ConfigurableApplicationContext
    private lateinit var api: ApiClient
    private lateinit var tokens: Map<String, String>
    private val ian get() = tokens.getValue("ian")
    private val csv get() = data.resolve("kinder-ledger.csv")
    private val jdbc get() = ctx.getBean(JdbcClient::class.java)

    @BeforeEach
    fun start() {
        ApiHarness.resetDatabase()
        data = ApiHarness.createDataRepo(tmp.resolve("data"))
        ctx = ApiHarness.start(data)
        api = ApiClient(ctx)
        tokens = api.provisionAll()
    }

    @AfterEach
    fun parityAndStop() {
        try {
            val file = CsvLedgerCodec.read(Files.readString(csv)).shouldBeInstanceOf<LedgerFile.V2>()
            LedgerValidator.validate(file.rows).shouldBeEmpty()
            ctx.getBean(LedgerRepository::class.java).findAll() shouldBe file.rows.map { it.value }
        } finally {
            ctx.close()
        }
    }

    private fun typeOf(r: HttpResponse<String>) = api.body(r)["type"].asString()
    private fun balance(owner: String, type: String) =
        api.body(api.get("/api/v1/balances", ian))["accounts"].values().single { it["owner"].asString() == owner && it["type"].asString() == type }["balance"].asString()

    private fun create(body: Map<String, Any?>) = api.call("POST", "/api/v1/transactions", ian, body)
    private fun entry(amount: String, kind: String = "deposit", owner: String = "elizabeth-rose", type: String = "spending", date: String = "2026-10-01", description: String = "Gift (test)", ack: Boolean = false) =
        mapOf("owner" to owner, "type" to type, "date" to date, "description" to description, "amount" to amount, "kind" to kind, "acknowledgeNegativeBalance" to ack)

    @Test
    fun `deposit and withdrawal take their sign from the kind`() {
        val dep = create(entry("20.00"))
        dep.statusCode() shouldBe 201
        api.body(dep)["transactions"].values().single()["amount"].asString() shouldBe "20.00"
        balance("elizabeth-rose", "spending") shouldBe "136.01"

        val wd = create(entry("6.01", kind = "withdrawal", description = "Expense (stickers)"))
        api.body(wd)["transactions"].values().single().let { it["amount"].asString() shouldBe "-6.01"; it["kind"].asString() shouldBe "withdrawal" }
        balance("elizabeth-rose", "spending") shouldBe "130.00"
    }

    @Test
    fun `create is validated`() {
        for (bad in listOf(
            entry("0.00"), entry("-5.00"), entry("5"), entry("5.001"), entry("5.00", kind = "allowance"), entry("5.00", kind = "gift"),
            entry("5.00", type = "gift"), entry("5.00", owner = "coop"), entry("5.00", date = "2026-10-04"), // future (today is 2026-10-03)
            entry("5.00", description = "  "), entry("5.00", description = "two\nlines"), entry("5.00", description = "x".repeat(201)),
        )) {
            create(bad).let { it.statusCode() shouldBe 400; typeOf(it) shouldBe "urn:kinder-ledger:validation" }
        }
        api.call("POST", "/api/v1/transactions", ian, mapOf("owner" to "connor-bouchard")).statusCode() shouldBe 400
        ApiHarness.commitCount(data) shouldBe 2
    }

    @Test
    fun `negative balance needs confirming (D-51)`() {
        val first = create(entry("200.00", kind = "withdrawal", description = "Expense (bike)"))
        first.statusCode() shouldBe 422
        typeOf(first) shouldBe "urn:kinder-ledger:negative-balance"
        api.body(first)["warnings"].values().single()["balance"].asString() shouldBe "-83.99"
        balance("elizabeth-rose", "spending") shouldBe "116.01"

        val confirmed = create(entry("200.00", kind = "withdrawal", description = "Expense (bike)", ack = true))
        confirmed.statusCode() shouldBe 201
        api.body(confirmed)["warnings"].values().single()["kind"].asString() shouldBe "negative-balance"
        api.body(api.get("/api/v1/balances", ian))["accounts"].values().single { it["owner"].asString() == "elizabeth-rose" && it["type"].asString() == "spending" }["negative"].asBoolean() shouldBe true
    }

    @Test
    fun `edit and void`() {
        val id = api.body(create(entry("20.00")))["transactions"].values().single()["id"].asString()
        fun patch(body: Map<String, Any?>) = api.call("PATCH", "/api/v1/transactions/$id", ian, body)

        api.body(patch(mapOf("amount" to "25.00", "description" to "Gift (Driscoll)")))["transactions"].values().single().let {
            it["amount"].asString() shouldBe "25.00"; it["description"].asString() shouldBe "Gift (Driscoll)"
        }
        patch(mapOf("amount" to "-25.00")).let { it.statusCode() shouldBe 422; typeOf(it) shouldBe "urn:kinder-ledger:invalid-change" }
        patch(mapOf("amount" to "25.00")).let { it.statusCode() shouldBe 422; typeOf(it) shouldBe "urn:kinder-ledger:invalid-change" } // no change
        patch(mapOf("date" to "2030-01-01")).statusCode() shouldBe 400
        api.call("PATCH", "/api/v1/transactions/00000000-0000-0000-0000-000000000009", ian, mapOf("amount" to "1.00")).statusCode() shouldBe 404

        api.body(api.call("POST", "/api/v1/transactions/$id/void", ian))["transactions"].values().single()["status"].asString() shouldBe "void"
        api.call("POST", "/api/v1/transactions/$id/void", ian).statusCode() shouldBe 422
        patch(mapOf("amount" to "1.00")).statusCode() shouldBe 422
        balance("elizabeth-rose", "spending") shouldBe "116.01"
        api.body(api.get("/api/v1/transactions/$id/history", ian)).values().map { it["action"].asString() } shouldContainExactly listOf("create", "edit", "void")
    }

    @Test
    fun `adjustment posts the difference to a verified balance, or nothing`() {
        fun adjust(verified: String, asOf: String = "2026-10-03") = api.call(
            "POST", "/api/v1/adjustments", ian,
            mapOf("owner" to "connor-bouchard", "type" to "spending", "asOf" to asOf, "verifiedBalance" to verified),
        )
        val r = api.body(adjust("200.00"))
        r["computedBalance"].asString() shouldBe "194.46"
        r["difference"].asString() shouldBe "5.54"
        r["transactions"].values().single().let {
            it["description"].asString() shouldBe "Audit (reconciliation)"; it["kind"].asString() shouldBe "adjustment"; it["date"].asString() shouldBe "2026-10-03"
        }
        balance("connor-bouchard", "spending") shouldBe "200.00"

        val again = api.body(adjust("200.00"))
        again["difference"].asString() shouldBe "0.00"
        again["transactions"].values().toList().shouldBeEmpty()

        api.body(adjust("150.00"))["difference"].asString() shouldBe "-50.00"
        adjust("1.00", asOf = "2026-10-10").statusCode() shouldBe 400
        adjust("12").statusCode() shouldBe 400
    }

    @Test
    fun `unfiltered export is byte-identical to the source of truth`() {
        val id = api.body(create(entry("20.00")))["transactions"].values().single()["id"].asString()
        api.call("POST", "/api/v1/transactions/$id/void", ian)
        val r = api.get("/api/v1/export.csv", ian)
        r.statusCode() shouldBe 200
        r.headers().firstValue("Content-Type").get() shouldStartWith "text/csv"
        r.headers().firstValue("Content-Disposition").get() shouldBe "attachment; filename=\"kinder-ledger.csv\""
        r.body() shouldBe Files.readString(csv)
    }

    @Test
    fun `filtered export uses the CSV v2 format and the filters`() {
        val id = api.body(create(entry("20.00", owner = "connor-bouchard", type = "savings")))["transactions"].values().single()["id"].asString()
        api.call("POST", "/api/v1/transactions/$id/void", ian)

        val account = api.get("/api/v1/export.csv?owner=connor-bouchard&type=savings", ian)
        account.headers().firstValue("Content-Disposition").get() shouldContain "kinder-ledger-connor-bouchard-savings.csv"
        val rows = CsvLedgerCodec.read(account.body()).shouldBeInstanceOf<LedgerFile.V2>().rows
        rows.map { it.value.owner }.toSet() shouldBe setOf(Owner.CONNOR)
        LedgerValidator.validate(rows).shouldBeEmpty() // one whole account: running balances still add up
        rows.last().value.status.code shouldBe "void"

        val posted2026 = CsvLedgerCodec.read(api.get("/api/v1/export.csv?owner=connor-bouchard&type=savings&from=2026-01-01&to=2026-12-31&includeVoid=false&kind=interest", ian).body())
            .shouldBeInstanceOf<LedgerFile.V2>().rows.map { it.value }
        posted2026.map { it.date.monthValue } shouldBe (1..9).toList()
        posted2026.all { it.kind.code == "interest" && it.isPosted } shouldBe true

        api.get("/api/v1/export.csv?kind=gift", ian).statusCode() shouldBe 400
        api.get("/api/v1/export.csv", tokens["aimee"]).statusCode() shouldBe 403
    }

    @Test
    fun `users can be listed and disabled, but not the admin`() {
        val list = api.body(api.get("/api/v1/users", ian)).values()
        list.map { it["username"].asString() } shouldContainExactly listOf("ian", "aimee", "kristin", "laurel", "matt", "micah", "michelle", "nora", "connor", "coop", "kate")
        list.map { it["role"].asString() } shouldContainExactly listOf("ADMIN") + List(7) { "CONTRIBUTOR" } + List(3) { "READ_OWN" }
        list.single { it["username"].asString() == "kate" }.let {
            it["owner"].asString() shouldBe "kathleen-bouchard"; it["hasPassword"].asBoolean() shouldBe true
            it["passwordStatus"].asString() shouldBe "set"; it["singleUseExpiresAt"].isNull shouldBe true
        }

        fun patch(user: String, enabled: Boolean) = api.call("PATCH", "/api/v1/users/$user", ian, mapOf("enabled" to enabled))
        patch("connor", false).statusCode() shouldBe 200
        api.get("/api/v1/balances", tokens["connor"]).statusCode() shouldBe 401
        api.call("POST", "/api/v1/auth/login", body = mapOf("username" to "connor", "password" to "final-connor-1")).statusCode() shouldBe 401
        patch("connor", true).statusCode() shouldBe 200
        api.login("connor", "final-connor-1")

        patch("ian", false).let { it.statusCode() shouldBe 422; typeOf(it) shouldBe "urn:kinder-ledger:cannot-disable-admin" }
        patch("nobody", false).statusCode() shouldBe 404
        api.call("PATCH", "/api/v1/users/connor", ian, emptyMap<String, Any>()).statusCode() shouldBe 400
        jdbc.sql("select action from audit_event where action like 'user_%abled' order by id").query(String::class.java).list() shouldBe listOf("user_disabled", "user_enabled")
    }

    @Test
    fun `role changes only between CONTRIBUTOR and READ_ALL, never for ian or kids, and sign the user out`() {
        fun patch(user: String, body: Map<String, Any?>) = api.call("PATCH", "/api/v1/users/$user", ian, body)

        patch("matt", mapOf("role" to "READ_ALL")).let { it.statusCode() shouldBe 200; api.body(it)["role"].asString() shouldBe "READ_ALL" }
        api.get("/api/v1/balances", tokens["matt"]).statusCode() shouldBe 401 // signed out
        val matt = api.login("matt", "final-matt-1")
        api.call("POST", "/api/v1/expenses", matt, mapOf("owner" to "elizabeth-rose", "date" to "2026-10-01", "description" to "Expense (x)", "amount" to "1.00")).statusCode() shouldBe 403

        // The same role is a no-op: no sign-out and no audit event.
        patch("matt", mapOf("role" to "READ_ALL")).statusCode() shouldBe 200
        api.get("/api/v1/balances", matt).statusCode() shouldBe 200
        patch("matt", mapOf("role" to "CONTRIBUTOR")).statusCode() shouldBe 200
        jdbc.sql("select (before->>'role') || '>' || (after->>'role') from audit_event where action = 'user_role_changed' order by id").query(String::class.java).list() shouldBe
            listOf("CONTRIBUTOR>READ_ALL", "READ_ALL>CONTRIBUTOR")

        patch("ian", mapOf("role" to "READ_ALL")).let { it.statusCode() shouldBe 422; typeOf(it) shouldBe "urn:kinder-ledger:cannot-change-admin-role" }
        patch("connor", mapOf("role" to "CONTRIBUTOR")).let { it.statusCode() shouldBe 422; typeOf(it) shouldBe "urn:kinder-ledger:invalid-role-change" }
        patch("matt", mapOf("role" to "ADMIN")).let { it.statusCode() shouldBe 422; typeOf(it) shouldBe "urn:kinder-ledger:invalid-role-change" }
        patch("matt", mapOf("role" to "READ_OWN")).let { it.statusCode() shouldBe 422; typeOf(it) shouldBe "urn:kinder-ledger:invalid-role-change" }
        patch("matt", mapOf("role" to "BOSS")).let { it.statusCode() shouldBe 400; typeOf(it) shouldBe "urn:kinder-ledger:validation" }
        patch("nobody", mapOf("role" to "READ_ALL")).statusCode() shouldBe 404

        // Role is applied before enabled, in one call.
        patch("laurel", mapOf("role" to "READ_ALL", "enabled" to false)).body().let { api.json.readTree(it) }.let {
            it["role"].asString() shouldBe "READ_ALL"; it["enabled"].asBoolean() shouldBe false
        }
    }

    @Test
    fun `the users list shows single-use status and expiry`() {
        fun view(user: String) = api.body(api.get("/api/v1/users", ian)).values().single { it["username"].asString() == user }
        fun shift(user: String, interval: String) = jdbc.sql("update app_user set password_issued_at = now() - interval '$interval' where username = ?").param(user).update()

        // A fresh database: ian's initial password is single-use but he has used it; micah has nothing yet.
        jdbc.sql("update app_user set password_hash = null, must_change_password = true, password_single_use = false, password_issued_at = null where username = 'nora'").update()
        view("nora")["passwordStatus"].asString() shouldBe "none"
        view("nora")["hasPassword"].asBoolean() shouldBe false

        api.call("POST", "/api/v1/users/nora/password", ian, mapOf("temporaryPassword" to "temp-nora-2")).statusCode() shouldBe 204
        val issued = view("nora")
        issued["passwordStatus"].asString() shouldBe "single-use"
        issued["mustChangePassword"].asBoolean() shouldBe true
        val expiry = java.time.Instant.parse(issued["singleUseExpiresAt"].asString())
        val expected = java.time.Instant.now().plus(java.time.Duration.ofDays(7))
        java.time.Duration.between(expiry, expected).abs().toMinutes() shouldBe 0L

        api.login("nora", "temp-nora-2")
        view("nora")["passwordStatus"].asString() shouldBe "used"
        view("nora")["hasPassword"].asBoolean() shouldBe false

        api.call("POST", "/api/v1/users/nora/password", ian, mapOf("temporaryPassword" to "temp-nora-3")).statusCode() shouldBe 204
        shift("nora", "7 days 1 minute")
        view("nora")["passwordStatus"].asString() shouldBe "expired"

        api.call("POST", "/api/v1/users/nora/password", ian, mapOf("temporaryPassword" to "temp-nora-4")).statusCode() shouldBe 204
        api.completeFirstSignIn(api.login("nora", "temp-nora-4"), "nora-final-1")
        view("nora").let { it["passwordStatus"].asString() shouldBe "set"; it["singleUseExpiresAt"].isNull shouldBe true }
    }

    @Test
    fun `status shows the ledger, the data repo, jobs and problems`() {
        val status = api.body(api.get("/api/v1/system/status", ian))
        status["ledger"]["state"].asString() shouldBe "loaded"
        status["ledger"]["rows"].asInt() shouldBe 3857
        status["dataRepo"]["message"].asString() shouldBe "migrate ledger to csv v2 (3857 rows)"
        status["catchUpAfter"].asString() shouldBe "2026-09-27"
        status["lastJob"]["message"].asString() shouldContain "catch-up (startup)"

        // A market-tier balance with no rate shows up as a problem (D-23).
        create(entry("3500.00", owner = "connor-bouchard", type = "savings"))
        ctx.getBean(AdjustableClock::class.java).set(LocalDateTime.parse("2026-10-26T12:00"))
        ctx.getBean(AllowanceService::class.java).catchUp()
        val after = api.body(api.get("/api/v1/system/status", ian))
        val problems = after["problems"].values().map { it["message"].asString() }
        problems.filter { "no market rate is set" in it } shouldHaveSize 1
        // No DATA_REPO_REMOTE in tests: push is skipped with a single warning (D-41).
        problems.filter { "DATA_REPO_REMOTE is not set" in it } shouldHaveSize 1
        after["dataRepo"]["author"].asString() shouldBe "system"
    }
}
