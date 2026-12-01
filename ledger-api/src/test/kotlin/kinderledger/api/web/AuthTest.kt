package kinderledger.api.web

import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith
import kinderledger.api.ApiClient
import kinderledger.api.ApiHarness
import kinderledger.api.auth.TokenService
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.security.oauth2.jose.jws.MacAlgorithm
import org.springframework.security.oauth2.jwt.JwsHeader
import org.springframework.security.oauth2.jwt.JwtClaimsSet
import org.springframework.security.oauth2.jwt.JwtEncoder
import org.springframework.security.oauth2.jwt.JwtEncoderParameters
import java.nio.file.Path
import java.time.Instant

/** Login, password changes and tokens (plan Phase 4, D-36, D-37). */
class AuthTest {

    @TempDir
    lateinit var tmp: Path
    private lateinit var data: Path
    private lateinit var ctx: ConfigurableApplicationContext
    private lateinit var api: ApiClient
    private val jdbc get() = ctx.getBean(JdbcClient::class.java)

    @BeforeEach
    fun start() {
        ApiHarness.resetDatabase()
        data = ApiHarness.createDataRepo(tmp.resolve("data"))
        ctx = ApiHarness.start(data)
        api = ApiClient(ctx)
    }

    @AfterEach
    fun stop() = ctx.close()

    private fun loginStatus(user: String, password: String) =
        api.call("POST", "/api/v1/auth/login", body = mapOf("username" to user, "password" to password))

    private fun ianVersion() = jdbc.sql("select token_version from app_user where username = 'ian'").query(Int::class.java).single()

    private fun type(response: java.net.http.HttpResponse<String>) = api.body(response)["type"].asString()

    @Test
    fun `ian's first login uses ADMIN_INITIAL_PASSWORD and must change it`() {
        val first = api.login("ian", ApiHarness.ADMIN_INITIAL_PASSWORD)
        api.body(api.get("/api/v1/me", first))["mustChangePassword"].asBoolean() shouldBe true

        val blocked = api.get("/api/v1/balances", first)
        blocked.statusCode() shouldBe 403
        type(blocked) shouldBe "urn:kinder-ledger:password-change-required"

        val changed = api.changePassword(first, ApiHarness.ADMIN_INITIAL_PASSWORD, "ian-password-1")
        api.get("/api/v1/balances", changed).statusCode() shouldBe 200
        loginStatus("ian", ApiHarness.ADMIN_INITIAL_PASSWORD).statusCode() shouldBe 401
        jdbc.sql("select password_hash from app_user where username = 'ian'").query(String::class.java).single() shouldStartWith "\$2a\$12\$"
    }

    @Test
    fun `failed logins look the same whatever the reason`() {
        val wrong = loginStatus("ian", "not-the-password")
        val unknown = loginStatus("mallory", "not-the-password")
        val noPassword = loginStatus("laurel", "anything-at-all") // seeded without a password
        jdbc.sql("update app_user set enabled = false where username = 'ian'").update()
        val disabled = loginStatus("ian", ApiHarness.ADMIN_INITIAL_PASSWORD)

        for (r in listOf(wrong, unknown, noPassword, disabled)) {
            r.statusCode() shouldBe 401
            r.body() shouldBe wrong.body()
        }
        api.body(wrong)["detail"].asString() shouldBe "invalid username or password"
    }

    @Test
    fun `unknown users cost a bcrypt check too, so timing doesn't reveal usernames`() {
        fun avgMillis(user: String) = (1..3).map {
            val start = System.nanoTime(); loginStatus(user, "not-the-password"); (System.nanoTime() - start) / 1e6
        }.average()
        avgMillis("ian") // warm up
        val known = avgMillis("ian")
        val unknown = avgMillis("mallory")
        (unknown / known) shouldBeGreaterThan 0.5
    }

    @Test
    fun `password rules and wrong current password are rejected`() {
        val pending = api.login("ian", ApiHarness.ADMIN_INITIAL_PASSWORD)
        fun change(token: String, current: String?, new: String) =
            api.call("POST", "/api/v1/auth/password", token, listOfNotNull(current?.let { "currentPassword" to it }, "newPassword" to new).toMap())

        // On the pending token no current password is needed, but the rules still apply.
        change(pending, null, "short").let { it.statusCode() shouldBe 400; type(it) shouldBe "urn:kinder-ledger:invalid-password" }
        change(pending, null, "x".repeat(73)).statusCode() shouldBe 400
        change(pending, null, "a-good-password").statusCode() shouldBe 200

        // On a normal token the current password is required and must match.
        val token = api.login("ian", "a-good-password")
        change(token, "wrong-current-pw", "another-good-pw").let { it.statusCode() shouldBe 400; type(it) shouldBe "urn:kinder-ledger:invalid-password" }
        change(token, null, "another-good-pw").statusCode() shouldBe 400
        change(token, "a-good-password", "short").statusCode() shouldBe 400
        change(token, "a-good-password", "a-good-password").statusCode() shouldBe 400
        change(token, "a-good-password", "another-good-pw").statusCode() shouldBe 200
    }

    @Test
    fun `temporary passwords force a change and are audited without hashes`() {
        val ian = api.changePassword(api.login("ian", ApiHarness.ADMIN_INITIAL_PASSWORD), ApiHarness.ADMIN_INITIAL_PASSWORD, "ian-password-1")
        api.call("POST", "/api/v1/users/Connor/password", ian, mapOf("temporaryPassword" to "temp-connor-1")).statusCode() shouldBe 204
        api.call("POST", "/api/v1/users/nobody/password", ian, mapOf("temporaryPassword" to "temp-nobody-1")).statusCode() shouldBe 404
        api.call("POST", "/api/v1/users/kate/password", ian, mapOf("temporaryPassword" to "short")).statusCode() shouldBe 400

        val temp = api.login("connor", "temp-connor-1")
        api.get("/api/v1/transactions", temp).statusCode() shouldBe 403
        val final = api.changePassword(temp, "temp-connor-1", "connor-final-1")
        api.get("/api/v1/transactions", final).statusCode() shouldBe 200

        val audit = jdbc.sql("select username || ':' || action || ':' || coalesce(after::text, '') from audit_event order by id").query(String::class.java).list()
        audit.joinToString("\n") shouldNotContain "\$2a\$"
        audit.map { it!!.substringBefore(":{") } shouldBe listOf("ian:user_password_changed", "ian:user_password_set", "connor:user_password_changed")
    }

    @Test
    fun `expired, tampered and foreign tokens are rejected`() {
        val good = api.changePassword(api.login("ian", ApiHarness.ADMIN_INITIAL_PASSWORD), ApiHarness.ADMIN_INITIAL_PASSWORD, "ian-password-1")
        api.get("/api/v1/balances", good).statusCode() shouldBe 200

        val encoder = ctx.getBean(JwtEncoder::class.java)
        val past = Instant.now().minusSeconds(3600)
        val expired = encoder.encode(
            JwtEncoderParameters.from(
                JwsHeader.with(MacAlgorithm.HS256).build(),
                JwtClaimsSet.builder().issuer(TokenService.ISSUER).subject("ian").issuedAt(past).expiresAt(past.plusSeconds(600))
                    .claim("role", "ADMIN").claim("pwd_change", false).claim("ver", ianVersion()).build(),
            ),
        ).tokenValue
        val tampered = good.dropLast(2) + (if (good.endsWith("AA")) "BB" else "AA")
        val (header, payload) = good.split(".")
        val forged = "$header.${payload.reversed()}.${good.substringAfterLast(".")}"

        for (bad in listOf(expired, tampered, forged, "not-a-jwt")) {
            val r = api.get("/api/v1/balances", bad)
            r.statusCode() shouldBe 401
            type(r) shouldBe "urn:kinder-ledger:unauthorized"
        }
    }

    @Test
    fun `ADMIN_INITIAL_PASSWORD is ignored once ian has a password`() {
        api.changePassword(api.login("ian", ApiHarness.ADMIN_INITIAL_PASSWORD), ApiHarness.ADMIN_INITIAL_PASSWORD, "ian-password-1")
        ctx.close()
        ctx = ApiHarness.start(data, "ledger.auth.admin-initial-password" to "a-different-initial-pw")
        api = ApiClient(ctx)
        loginStatus("ian", "a-different-initial-pw").statusCode() shouldBe 401
        loginStatus("ian", "ian-password-1").statusCode() shouldBe 200
    }

    @Test
    fun `disabling a user or resetting a password ends existing logins at once (R-31)`() {
        val ian = api.changePassword(api.login("ian", ApiHarness.ADMIN_INITIAL_PASSWORD), ApiHarness.ADMIN_INITIAL_PASSWORD, "ian-password-1")
        api.call("POST", "/api/v1/users/kate/password", ian, mapOf("temporaryPassword" to "temp-kate-1")).statusCode() shouldBe 204
        val pending = api.login("kate", "temp-kate-1")
        val kate = api.changePassword(pending, "temp-kate-1", "kate-final-1")
        api.get("/api/v1/me", pending).statusCode() shouldBe 401 // superseded by her own change
        api.get("/api/v1/balances", kate).statusCode() shouldBe 200

        api.call("POST", "/api/v1/users/kate/password", ian, mapOf("temporaryPassword" to "temp-kate-2")).statusCode() shouldBe 204
        api.get("/api/v1/balances", kate).let { it.statusCode() shouldBe 401; type(it) shouldBe "urn:kinder-ledger:unauthorized" }
        val again = api.changePassword(api.login("kate", "temp-kate-2"), "temp-kate-2", "kate-final-2")
        api.get("/api/v1/balances", again).statusCode() shouldBe 200

        jdbc.sql("update app_user set enabled = false where username = 'kate'").update()
        api.get("/api/v1/balances", again).statusCode() shouldBe 401
        api.get("/api/v1/balances", ian).statusCode() shouldBe 200
    }

    @Test
    fun `health is public and ledger endpoints need a token`() {
        api.get("/actuator/health/readiness", null).statusCode() shouldBe 200
        api.get("/api/v1/balances", null).statusCode() shouldBe 401
        api.get("/actuator/env", null).statusCode() shouldNotBe 200
    }
}
