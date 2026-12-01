package kinderledger.api.web

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kinderledger.api.ApiClient
import kinderledger.api.ApiHarness
import kinderledger.api.ledger.LedgerRepository
import kinderledger.domain.LedgerValidator
import kinderledger.domain.csv.CsvLedgerCodec
import kinderledger.domain.csv.LedgerFile
import io.kotest.matchers.types.shouldBeInstanceOf
import org.eclipse.jgit.api.Git
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.jdbc.core.simple.JdbcClient
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path

/** Expenses by contributors and ian (D-89, D-90): Spending withdrawals that carry the caller's name. */
class ExpenseApiTest {

    @TempDir
    lateinit var tmp: Path
    private lateinit var data: Path
    private lateinit var ctx: ConfigurableApplicationContext
    private lateinit var api: ApiClient
    private lateinit var tokens: Map<String, String>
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

    private fun expense(user: String, amount: String = "12.34", owner: String = "elizabeth-rose", date: String = "2026-10-01", description: String = "Expense (art supplies)", ack: Boolean = false) =
        api.call("POST", "/api/v1/expenses", tokens.getValue(user), mapOf("owner" to owner, "date" to date, "description" to description, "amount" to amount, "acknowledgeNegativeBalance" to ack))

    private fun spending(owner: String) =
        api.body(api.get("/api/v1/balances", tokens.getValue("ian")))["accounts"].values().single { it["owner"].asString() == owner && it["type"].asString() == "spending" }["balance"].asString()

    @Test
    fun `a contributor's expense is a Spending withdrawal with their name in the audit and the commit`() {
        val r = expense("micah")
        r.statusCode() shouldBe 201
        val row = api.body(r)["transactions"].values().single()
        row["amount"].asString() shouldBe "-12.34"
        row["type"].asString() shouldBe "spending"
        row["kind"].asString() shouldBe "withdrawal"
        spending("elizabeth-rose") shouldBe "103.67"

        val id = row["id"].asString()
        jdbc.sql("select a.username || ':' || a.action from audit_event a where a.txn_id = ?::uuid").param(id)
            .query(String::class.java).list() shouldBe listOf("micah:create")
        ApiHarness.lastCommitMessage(data).trim() shouldBe "create $id by micah: Expense (art supplies) -12.34"
        Git.open(data.toFile()).use { git -> git.log().setMaxCount(1).call().single().authorIdent.name } shouldBe "micah"
    }

    @Test
    fun `expenses are validated like admin entries (D-71)`() {
        for (bad in listOf(
            expense("micah", amount = "-5.00"), expense("micah", amount = "0.00"), expense("micah", amount = "5"),
            expense("micah", date = "2026-10-04"), // future: today is 2026-10-03
            expense("micah", description = "  "), expense("micah", description = "x".repeat(201)), expense("micah", description = "two\nlines"),
            expense("micah", owner = "nobody"),
        )) {
            bad.statusCode() shouldBe 400
            typeOf(bad) shouldBe "urn:kinder-ledger:validation"
        }
        ApiHarness.commitCount(data) shouldBe 2
    }

    @Test
    fun `an expense below 0 needs confirming (D-51, D-90)`() {
        val first = expense("micah", amount = "200.00")
        first.statusCode() shouldBe 422
        typeOf(first) shouldBe "urn:kinder-ledger:negative-balance"
        spending("elizabeth-rose") shouldBe "116.01"
        ApiHarness.commitCount(data) shouldBe 2

        expense("micah", amount = "200.00", ack = true).statusCode() shouldBe 201
        spending("elizabeth-rose") shouldBe "-83.99"
    }

    @Test
    fun `contributors can't edit or void, not even their own expense (D-89)`() {
        val id = api.body(expense("micah"))["transactions"].values().single()["id"].asString()
        val micah = tokens.getValue("micah")

        api.call("PATCH", "/api/v1/transactions/$id", micah, mapOf("amount" to "-1.00")).statusCode() shouldBe 403
        api.call("POST", "/api/v1/transactions/$id/void", micah).statusCode() shouldBe 403
        api.call("POST", "/api/v1/transactions", micah, mapOf("owner" to "elizabeth-rose", "type" to "spending", "date" to "2026-10-01", "description" to "Gift (x)", "amount" to "1.00", "kind" to "deposit")).statusCode() shouldBe 403
        api.call("POST", "/api/v1/adjustments", micah, mapOf("owner" to "elizabeth-rose", "type" to "spending", "asOf" to "2026-10-03", "verifiedBalance" to "1.00")).statusCode() shouldBe 403

        api.call("POST", "/api/v1/transactions/$id/void", tokens.getValue("ian")).statusCode() shouldBe 200
        spending("elizabeth-rose") shouldBe "116.01"
    }

    @Test
    fun `kids can't add expenses, ian can`() {
        for (kid in listOf("connor", "kate", "coop")) expense(kid).statusCode() shouldBe 403
        expense("aimee").statusCode() shouldBe 201 // a contributor until D-89's role change below
        api.call("PATCH", "/api/v1/users/aimee", tokens.getValue("ian"), mapOf("role" to "READ_ALL")).statusCode() shouldBe 200
        expense("aimee").statusCode() shouldBe 401 // her token is gone
        api.login("aimee", "final-aimee-1").let { api.call("POST", "/api/v1/expenses", it, mapOf("owner" to "elizabeth-rose", "date" to "2026-10-01", "description" to "Expense (x)", "amount" to "1.00")).statusCode() shouldBe 403 }

        val r = expense("ian", owner = "connor-bouchard", description = "Expense (pizza)", amount = "5.00")
        r.statusCode() shouldBe 201
        api.body(r)["transactions"].values().single()["amount"].asString() shouldBe "-5.00"
    }
}
