package kinderledger.api.web

import io.kotest.matchers.shouldBe
import kinderledger.api.ApiClient
import kinderledger.api.ApiHarness
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.jdbc.core.simple.JdbcClient
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Single-use passwords (D-91, D-99): one sign-in, a new password of the user's own, and an expiry. */
class SingleUsePasswordTest {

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

    private fun restart(vararg extra: Pair<String, Any>) {
        ctx.close()
        ctx = ApiHarness.start(data, *extra)
        api = ApiClient(ctx)
    }

    private fun loginCall(user: String, password: String) =
        api.call("POST", "/api/v1/auth/login", body = mapOf("username" to user, "password" to password))

    private fun ian() = api.completeFirstSignIn(api.login("ian", ApiHarness.ADMIN_INITIAL_PASSWORD), "ian-password-1")

    private fun issue(ian: String, user: String, password: String) {
        val r = api.call("POST", "/api/v1/users/$user/password", ian, mapOf("temporaryPassword" to password))
        r.statusCode() shouldBe 204
    }

    private fun hasHash(user: String) =
        jdbc.sql("select password_hash is not null from app_user where username = ?").param(user).query(Boolean::class.java).single()

    private fun setIssuedAgo(user: String, interval: String) {
        jdbc.sql("update app_user set password_issued_at = now() - interval '$interval' where username = ?").param(user).update() shouldBe 1
    }

    private fun type(r: java.net.http.HttpResponse<String>) = api.body(r)["type"].asString()

    @Test
    fun `a single-use password works for exactly one sign-in`() {
        val ian = ian()
        issue(ian, "kate", "temp-kate-1")
        hasHash("kate") shouldBe true

        loginCall("kate", "temp-kate-1").statusCode() shouldBe 200
        hasHash("kate") shouldBe false

        val second = loginCall("kate", "temp-kate-1")
        second.statusCode() shouldBe 401
        second.body() shouldBe loginCall("mallory", "temp-kate-1").body()
    }

    @Test
    fun `the pending token reaches only me and the password change`() {
        val ian = ian()
        issue(ian, "micah", "temp-micah-1")
        val pending = api.login("micah", "temp-micah-1")

        api.get("/api/v1/me", pending).statusCode() shouldBe 200
        for (path in listOf("/api/v1/balances", "/api/v1/transactions", "/api/v1/children", "/api/v1/users")) {
            val r = api.get(path, pending)
            r.statusCode() shouldBe 403
            type(r) shouldBe "urn:kinder-ledger:password-change-required"
        }
        val expense = api.call("POST", "/api/v1/expenses", pending, mapOf("owner" to "elizabeth-rose", "date" to "2026-10-01", "description" to "Expense (x)", "amount" to "1.00"))
        expense.statusCode() shouldBe 403
        type(expense) shouldBe "urn:kinder-ledger:password-change-required"
        api.call("POST", "/api/v1/transactions", pending, mapOf("owner" to "x")).statusCode() shouldBe 403
    }

    @Test
    fun `the first change needs no current password and ends single-use`() {
        val ian = ian()
        issue(ian, "kate", "temp-kate-1")
        val pending = api.login("kate", "temp-kate-1")
        val token = api.completeFirstSignIn(pending, "kate-final-1")
        api.get("/api/v1/balances", token).statusCode() shouldBe 200

        jdbc.sql("select password_single_use from app_user where username = 'kate'").query(Boolean::class.java).single() shouldBe false
        jdbc.sql("select password_issued_at is null from app_user where username = 'kate'").query(Boolean::class.java).single() shouldBe true
        jdbc.sql("select must_change_password from app_user where username = 'kate'").query(Boolean::class.java).single() shouldBe false
        repeat(2) { loginCall("kate", "kate-final-1").statusCode() shouldBe 200 }
    }

    @Test
    fun `an expired single-use password fails`() {
        val ian = ian()
        issue(ian, "kate", "temp-kate-1")
        setIssuedAgo("kate", "7 days 1 minute")
        loginCall("kate", "temp-kate-1").statusCode() shouldBe 401
        hasHash("kate") shouldBe true // nothing was consumed

        issue(ian, "kate", "temp-kate-2")
        setIssuedAgo("kate", "6 days 23 hours")
        loginCall("kate", "temp-kate-2").statusCode() shouldBe 200

        // The window is configurable.
        restart("ledger.auth.single-use-password-days" to 1)
        val ian2 = api.login("ian", "ian-password-1")
        issue(ian2, "connor", "temp-connor-1")
        issue(ian2, "coop", "temp-coop-1")
        setIssuedAgo("connor", "23 hours")
        setIssuedAgo("coop", "25 hours")
        loginCall("connor", "temp-connor-1").statusCode() shouldBe 200
        loginCall("coop", "temp-coop-1").statusCode() shouldBe 401
    }

    @Test
    fun `a lost session needs a new password`() {
        val ian = ian()
        issue(ian, "kate", "temp-kate-1")
        val lost = api.login("kate", "temp-kate-1") // the browser closed before she chose a password
        loginCall("kate", "temp-kate-1").statusCode() shouldBe 401

        issue(ian, "kate", "temp-kate-2")
        loginCall("kate", "temp-kate-2").statusCode() shouldBe 200
        api.get("/api/v1/me", lost).statusCode() shouldBe 401
    }

    @Test
    fun `two sign-ins racing on one single-use password let exactly one through`() {
        val ian = ian()
        val pool = Executors.newFixedThreadPool(2)
        try {
            for (user in listOf("kate", "connor", "coop")) {
                issue(ian, user, "temp-$user-1")
                val ready = CountDownLatch(2)
                val go = CountDownLatch(1)
                val results = (1..2).map {
                    pool.submit<Int> {
                        ready.countDown()
                        go.await()
                        loginCall(user, "temp-$user-1").statusCode()
                    }
                }
                ready.await(5, TimeUnit.SECONDS)
                go.countDown()
                results.map { it.get(30, TimeUnit.SECONDS) }.sorted() shouldBe listOf(200, 401)
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `ADMIN_INITIAL_PASSWORD is single-use and comes back on restart only while ian has none`() {
        jdbc.sql("select password_single_use from app_user where username = 'ian'").query(Boolean::class.java).single() shouldBe true
        loginCall("ian", ApiHarness.ADMIN_INITIAL_PASSWORD).statusCode() shouldBe 200
        loginCall("ian", ApiHarness.ADMIN_INITIAL_PASSWORD).statusCode() shouldBe 401
        hasHash("ian") shouldBe false

        restart() // signed in but never chose a password: the initial password is applied again
        hasHash("ian") shouldBe true
        api.completeFirstSignIn(api.login("ian", ApiHarness.ADMIN_INITIAL_PASSWORD), "ian-password-1")

        restart("ledger.auth.admin-initial-password" to "a-different-initial-pw")
        loginCall("ian", "a-different-initial-pw").statusCode() shouldBe 401
        loginCall("ian", "ian-password-1").statusCode() shouldBe 200
    }

    @Test
    fun `an expired ADMIN_INITIAL_PASSWORD is renewed at the next start`() {
        setIssuedAgo("ian", "8 days")
        loginCall("ian", ApiHarness.ADMIN_INITIAL_PASSWORD).statusCode() shouldBe 401

        restart("ledger.auth.admin-initial-password" to "renewed-initial-pw")
        loginCall("ian", ApiHarness.ADMIN_INITIAL_PASSWORD).statusCode() shouldBe 401
        loginCall("ian", "renewed-initial-pw").statusCode() shouldBe 200
    }
}
