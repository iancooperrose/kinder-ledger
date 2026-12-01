package kinderledger.api.web

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kinderledger.api.ApiClient
import kinderledger.api.ApiHarness
import kinderledger.api.auth.TokenService
import kinderledger.api.ledger.LedgerOperation
import kinderledger.api.ledger.LedgerRepository
import kinderledger.api.ledger.LedgerWriter
import kinderledger.api.ledger.WriteRequest
import kinderledger.domain.AccountType
import kinderledger.domain.Owner
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.security.oauth2.jose.jws.MacAlgorithm
import org.springframework.security.oauth2.jwt.JwsHeader
import org.springframework.security.oauth2.jwt.JwtClaimsSet
import org.springframework.security.oauth2.jwt.JwtEncoder
import org.springframework.security.oauth2.jwt.JwtEncoderParameters
import java.nio.file.Files
import java.time.Instant
import java.util.UUID

/** Every user against every endpoint (plan Phase 4 gate, §4.7, D-30, D-32, D-38). */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AccessMatrixTest {

    private lateinit var ctx: ConfigurableApplicationContext
    private lateinit var api: ApiClient
    private lateinit var tokens: MutableMap<String, String>
    private lateinit var connorTxn: UUID
    private lateinit var kateTxn: UUID

    @BeforeAll
    fun start() {
        ApiHarness.resetDatabase()
        val data = ApiHarness.createDataRepo(Files.createTempDirectory("kl-matrix").resolve("data"))
        ctx = ApiHarness.start(data)
        api = ApiClient(ctx)
        tokens = api.provisionAll().toMutableMap()
        // aimee becomes READ_ALL so one read-only adult is still tested; the other adults are contributors (D-89, D-102).
        api.call("PATCH", "/api/v1/users/aimee", tokens.getValue("ian"), mapOf("role" to "READ_ALL")).statusCode() shouldBe 200
        tokens["aimee"] = api.login("aimee", "final-aimee-1")
        val rows = ctx.getBean(LedgerRepository::class.java).findAll()
        connorTxn = rows.last { it.owner == Owner.CONNOR }.id
        kateTxn = rows.last { it.owner == Owner.KATHLEEN && it.type == AccountType.SAVINGS }.id
        // One edit to Kate's account so there's history to see (or not).
        ctx.getBean(LedgerWriter::class.java).write(WriteRequest("ian", listOf(LedgerOperation.Update(kateTxn, description = "Interest (6.17% APR) checked"))))
        ctx.getBean(JdbcClient::class.java)
            .sql("insert into allowance_override (owner_id, sunday, mode, reason, created_by) values ('kathleen-bouchard', date '2026-10-18', 'half', 'room not cleaned', 'ian')").update()
    }

    @AfterAll
    fun stop() = ctx.close()

    /** What a user may see: null = every child. */
    private fun ownerOf(user: String): Owner? = mapOf("connor" to Owner.CONNOR, "kate" to Owner.KATHLEEN, "coop" to Owner.ELIZABETH)[user]
    private fun isAdmin(user: String) = user == "ian"
    private fun canAddExpense(user: String) = isAdmin(user) || user in setOf("matt", "michelle", "kristin", "laurel", "micah", "nora")
    private fun sees(user: String, owner: Owner) = ownerOf(user)?.let { it == owner } ?: true

    sealed interface Expect {
        data class Status(val code: Int) : Expect
        /** Allowed through security; the endpoint itself arrives in a later phase. */
        data object PassesSecurity : Expect
    }

    data class Case(val name: String, val method: String, val path: () -> String, val expect: (String) -> Expect, val body: Any? = null) {
        override fun toString() = name
    }

    private val ok = Expect.Status(200)
    private fun scoped(owner: Owner) = { u: String -> if (sees(u, owner)) ok else Expect.Status(404) }
    private val everyone = { _: String -> ok }
    private val adminOnly = { u: String -> if (isAdmin(u)) Expect.PassesSecurity else Expect.Status(403) }
    /** Contributors and ian get past security and fail validation (400), so the fixture stays clean. */
    private val contributorOrAdmin = { u: String -> if (canAddExpense(u)) Expect.Status(400) else Expect.Status(403) }
    private val adminNotFound = { u: String -> if (isAdmin(u)) Expect.Status(404) else Expect.Status(403) }

    fun cases(): List<Case> = listOf(
        Case("GET me", "GET", { "/api/v1/me" }, everyone),
        Case("GET children", "GET", { "/api/v1/children" }, everyone),
        Case("GET balances", "GET", { "/api/v1/balances" }, everyone),
        Case("GET transactions", "GET", { "/api/v1/transactions" }, everyone),
        Case("GET transactions owner=kathleen", "GET", { "/api/v1/transactions?owner=kathleen-bouchard" }, everyone),
        Case("GET Connor's transaction", "GET", { "/api/v1/transactions/$connorTxn" }, scoped(Owner.CONNOR)),
        Case("GET Connor's transaction history", "GET", { "/api/v1/transactions/$connorTxn/history" }, scoped(Owner.CONNOR)),
        Case("GET Kate's transaction", "GET", { "/api/v1/transactions/$kateTxn" }, scoped(Owner.KATHLEEN)),
        Case("GET Kate's transaction history", "GET", { "/api/v1/transactions/$kateTxn/history" }, scoped(Owner.KATHLEEN)),
        Case("GET unknown transaction", "GET", { "/api/v1/transactions/${UUID(0, 0)}" }, { Expect.Status(404) }),
        Case("GET audit events", "GET", { "/api/v1/audit-events" }, everyone),
        Case("GET Kate's overrides", "GET", { "/api/v1/children/kathleen-bouchard/overrides" }, scoped(Owner.KATHLEEN)),
        Case("GET Elizabeth's overrides", "GET", { "/api/v1/children/elizabeth-rose/overrides" }, scoped(Owner.ELIZABETH)),
        Case("GET export.csv", "GET", { "/api/v1/export.csv" }, adminOnly),
        Case("GET users", "GET", { "/api/v1/users" }, adminOnly),
        Case("GET system status", "GET", { "/api/v1/system/status" }, adminOnly),
        Case("GET interest settings", "GET", { "/api/v1/settings/interest" }, adminOnly),
        Case("PUT interest settings", "PUT", { "/api/v1/settings/interest" }, adminOnly, mapOf("marketMonthlyRate" to "0.0030")),
        Case("POST transactions", "POST", { "/api/v1/transactions" }, adminOnly, mapOf("amount" to "1.00")),
        Case("POST expenses", "POST", { "/api/v1/expenses" }, contributorOrAdmin, mapOf("amount" to "1.00")),
        // Admin cases below must not change the shared fixture: unknown ids and unused Sundays.
        Case("PATCH a transaction", "PATCH", { "/api/v1/transactions/${UUID(0, 1)}" }, adminNotFound, mapOf("amount" to "1.00")),
        Case("POST void", "POST", { "/api/v1/transactions/${UUID(0, 1)}/void" }, adminNotFound),
        Case("POST adjustments", "POST", { "/api/v1/adjustments" }, adminOnly, mapOf("balance" to "1.00")),
        Case("POST interest postings", "POST", { "/api/v1/interest/postings" }, adminOnly, mapOf("month" to "2026-10")),
        Case("PUT override", "PUT", { "/api/v1/children/kathleen-bouchard/overrides/2026-11-01" }, adminOnly, mapOf("mode" to "half", "reason" to "x")),
        Case("DELETE override", "DELETE", { "/api/v1/children/kathleen-bouchard/overrides/2026-11-08" }, adminNotFound),
        Case("PATCH a user", "PATCH", { "/api/v1/users/nobody" }, adminNotFound, mapOf("enabled" to true)),
        Case("PATCH a user's role", "PATCH", { "/api/v1/users/nobody" }, adminNotFound, mapOf("role" to "READ_ALL")),
        Case("POST catch-up", "POST", { "/api/v1/jobs/catch-up" }, adminOnly),
        Case("POST another user's password", "POST", { "/api/v1/users/nobody/password" }, adminNotFound, mapOf("temporaryPassword" to "temporary-1")),
    )

    fun matrix(): List<Arguments> = ApiClient.USERS.flatMap { user -> cases().map { Arguments.of(user, it) } }

    @ParameterizedTest(name = "{0}: {1}")
    @MethodSource("matrix")
    fun `user x endpoint`(user: String, case: Case) {
        val r = api.call(case.method, case.path(), tokens.getValue(user), case.body)
        when (val e = case.expect(user)) {
            is Expect.Status -> r.statusCode() shouldBe e.code
            Expect.PassesSecurity -> { r.statusCode() shouldNotBe 401; r.statusCode() shouldNotBe 403 }
        }
    }

    private fun pendingToken(user: String): String {
        val jdbc = ctx.getBean(JdbcClient::class.java)
        val version = jdbc.sql("select token_version from app_user where username = ?").param(user).query(Int::class.java).single()
        val role = jdbc.sql("select role from app_user where username = ?").param(user).query(String::class.java).single()
        val now = Instant.now()
        return ctx.getBean(JwtEncoder::class.java).encode(
            JwtEncoderParameters.from(
                JwsHeader.with(MacAlgorithm.HS256).build(),
                JwtClaimsSet.builder().issuer(TokenService.ISSUER).subject(user).issuedAt(now).expiresAt(now.plusSeconds(600))
                    .claim(TokenService.ROLE, role).claim(TokenService.PWD_CHANGE, true).claim(TokenService.VERSION, version).build(),
            ),
        ).tokenValue
    }

    fun pendingMatrix(): List<Arguments> = cases().map { Arguments.of(it) }

    @ParameterizedTest(name = "pending nora: {0}")
    @MethodSource("pendingMatrix")
    fun `pending password change x endpoint`(case: Case) {
        val r = api.call(case.method, case.path(), pendingToken("nora"), case.body)
        if (case.name == "GET me") {
            r.statusCode() shouldBe 200
        } else {
            r.statusCode() shouldBe 403
            api.body(r)["type"].asString() shouldBe "urn:kinder-ledger:password-change-required"
        }
    }

    @ParameterizedTest(name = "anonymous: {0}")
    @MethodSource("cases")
    fun `no token is 401 everywhere`(case: Case) {
        api.call(case.method, case.path(), null, case.body).statusCode() shouldBe 401
    }

    private fun json(path: String, user: String) = api.body(api.get(path, tokens.getValue(user)).also { it.statusCode() shouldBe 200 })

    @Test
    fun `own-account users only ever get their own child's rows`() {
        for ((user, owner) in listOf("connor" to Owner.CONNOR, "kate" to Owner.KATHLEEN, "coop" to Owner.ELIZABETH)) {
            val all = json("/api/v1/transactions?size=500", user)
            all["items"].values().map { it["owner"].asString() }.toSet() shouldContainExactly setOf(owner.slug)
            val expectedTotal = ctx.getBean(LedgerRepository::class.java).findAll().count { it.owner == owner && it.isPosted }.toLong()
            all["total"].asLong() shouldBe expectedTotal

            for (other in Owner.entries - owner) {
                json("/api/v1/transactions?owner=${other.slug}", user)["total"].asLong() shouldBe 0L
            }
            json("/api/v1/children", user).values().map { it["id"].asString() } shouldContainExactly listOf(owner.slug)
            json("/api/v1/balances", user)["accounts"].values().map { it["owner"].asString() to it["type"].asString() } shouldContainExactly
                listOf(owner.slug to "spending", owner.slug to "savings")
        }
    }

    @Test
    fun `read-all and contributor users see every child`() {
        json("/api/v1/children", "aimee").values().map { it["id"].asString() } shouldContainExactly Owner.entries.map { it.slug }
        json("/api/v1/children", "micah").values().map { it["id"].asString() } shouldContainExactly Owner.entries.map { it.slug }
        json("/api/v1/balances", "aimee")["accounts"].size() shouldBe 6
        json("/api/v1/balances", "micah")["accounts"].size() shouldBe 6
        json("/api/v1/transactions?size=1", "aimee")["total"].asLong() shouldBe 3857L
        json("/api/v1/transactions?size=1", "micah")["total"].asLong() shouldBe 3857L
    }

    @Test
    fun `balances as of the seed cutoff match the export`() {
        val accounts = json("/api/v1/balances?asOf=2026-10-03", "aimee")["accounts"].values().associate { (it["owner"].asString() + "/" + it["type"].asString()) to it["balance"].asString() }
        accounts shouldBe mapOf(
            "connor-bouchard/spending" to "194.46", "connor-bouchard/savings" to "6992.64",
            "kathleen-bouchard/spending" to "116.42", "kathleen-bouchard/savings" to "4782.36",
            "elizabeth-rose/spending" to "116.01", "elizabeth-rose/savings" to "3669.07",
        )
    }

    @Test
    fun `edit history and withholding are visible only within scope (D-38)`() {
        json("/api/v1/transactions/$kateTxn/history", "kate").values().map { it["action"].asString() } shouldContainExactly listOf("edit")
        json("/api/v1/audit-events", "kate").values().map { it["action"].asString() } shouldContainExactly listOf("edit")
        json("/api/v1/audit-events", "aimee").values().map { it["action"].asString() } shouldContainExactly listOf("edit")
        json("/api/v1/audit-events", "connor").values().shouldBeEmpty()
        // ian sees user events too (password changes and temporary passwords).
        json("/api/v1/audit-events", "ian").size() shouldBeGreaterThan 9
        json("/api/v1/children/kathleen-bouchard/overrides", "kate").values().map { it["reason"].asString() } shouldContainExactly listOf("room not cleaned")
    }

    @Test
    fun `filters and paging work`() {
        val page = json("/api/v1/transactions?owner=kathleen-bouchard&type=savings&from=2026-01-01&to=2026-12-31&kind=interest&sort=asc&size=3", "ian")
        page["items"].size() shouldBe 3
        page["items"].values().map { it["kind"].asString() }.toSet() shouldBe setOf("interest")
        page["items"].first()["date"].asString() shouldBe "2026-01-25"
        json("/api/v1/transactions?q=bad%20batch%20loan", "ian")["items"].values().map { it["description"].asString() } shouldContainExactly listOf("HouseBank Interest (Bad Batch Loan)")
        api.get("/api/v1/transactions?size=501", tokens["ian"]).statusCode() shouldBe 400
        api.get("/api/v1/transactions?type=gift", tokens["ian"]).statusCode() shouldBe 400
        api.get("/api/v1/transactions?from=4/2/2026", tokens["ian"]).statusCode() shouldBe 400
    }

}
