package kinderledger.e2e

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.security.SecureRandom
import java.util.Base64

/**
 * A throwaway compose stack for the acceptance run (plan Phase 10): project `kinder-ledger-e2e`, its own
 * ports and env file, a data repo made from the frozen seed, and the ledger clock fixed at the seed
 * cutoff (D-81). Like `ops/smoke.sh`, it never reads `.env` or touches `./data` or the real database.
 */
object E2eStack {
    val root: Path = Path.of(System.getProperty("kinderledger.root") ?: error("kinderledger.root not set"))
    const val UI_PORT = 28080
    const val API_PORT = 28081
    const val DB_PORT = 25434
    const val UI = "http://127.0.0.1:$UI_PORT"
    private const val API = "http://127.0.0.1:$API_PORT/api/v1"

    const val ADMIN_INITIAL_PASSWORD = "e2e-admin-initial"
    const val ADMIN_PASSWORD = "e2e-admin-changed"

    /** The seed cutoff: catch-up has nothing to post yet, so the dashboard shows the seed balances. */
    const val START = "2026-10-03T12:00"

    private val tmp: Path = Files.createTempDirectory("kl-e2e").toRealPath()
    val dataDir: Path = tmp.resolve("data")
    private val envFile: Path = tmp.resolve("env")
    private val http = HttpClient.newHttpClient()

    fun up() {
        run(listOf("ops/init-data-repo.sh", dataDir.toString()))
        val random = SecureRandom()
        fun secret(bytes: Int) = Base64.getEncoder().encodeToString(ByteArray(bytes).also(random::nextBytes))
        Files.writeString(
            envFile,
            """
            POSTGRES_DB=kinder_ledger
            POSTGRES_USER=kinder_ledger
            POSTGRES_PASSWORD=${secret(16).filter(Char::isLetterOrDigit)}
            POSTGRES_PORT=$DB_PORT
            API_PORT=$API_PORT
            UI_PORT=$UI_PORT
            HTTPS_PORT=28443
            HTTP_PORT=28088
            SITE_ADDRESSES=localhost
            DATA_DIR=$dataDir
            CADDY_DIR=${tmp.resolve("caddy")}
            JWT_SECRET=${secret(48)}
            ADMIN_INITIAL_PASSWORD=$ADMIN_INITIAL_PASSWORD
            LEDGER_CATCHUP_ON_START=true
            LEDGER_FIXED_CLOCK=$START
            TZ=America/New_York
            """.trimIndent() + "\n",
        )
        compose("up", "-d", "--build", "--wait")
    }

    fun down() {
        if (System.getenv("E2E_KEEP") == "1") {
            println("E2E_KEEP=1: kept project kinder-ledger-e2e and $tmp (UI $UI)")
            return
        }
        runCatching { compose("down", "-v", "--remove-orphans") }
        tmp.toFile().deleteRecursively()
    }

    /** Moves the API's ledger clock (`PUT /api/v1/test/clock`, admin only). */
    fun setClock(at: String) {
        val token = """"token"\s*:\s*"([^"]+)"""".toRegex().find(
            post("/auth/login", """{"username":"ian","password":"$ADMIN_PASSWORD"}""", null),
        )?.groupValues?.get(1) ?: error("ian can't sign in to move the clock")
        val request = HttpRequest.newBuilder(URI("$API/test/clock"))
            .header("Content-Type", "application/json").header("Authorization", "Bearer $token")
            .PUT(HttpRequest.BodyPublishers.ofString("""{"at":"$at"}""")).build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofString())
        check(response.statusCode() == 200) { "set clock: ${response.statusCode()} ${response.body()}" }
    }

    private fun post(path: String, json: String, token: String?): String {
        val request = HttpRequest.newBuilder(URI("$API$path")).header("Content-Type", "application/json")
            .also { b -> token?.let { b.header("Authorization", "Bearer $it") } }
            .POST(HttpRequest.BodyPublishers.ofString(json)).build()
        return http.send(request, HttpResponse.BodyHandlers.ofString()).body()
    }

    private fun compose(vararg args: String) = run(
        listOf("docker", "compose") + args,
        mapOf("COMPOSE_PROJECT_NAME" to "kinder-ledger-e2e", "COMPOSE_ENV_FILES" to envFile.toString(), "DATA_DIR" to dataDir.toString()),
    )

    private fun run(command: List<String>, env: Map<String, String> = emptyMap()) {
        val process = ProcessBuilder(command).directory(root.toFile()).inheritIO().also { it.environment().putAll(env) }.start()
        check(process.waitFor() == 0) { "failed: ${command.joinToString(" ")}" }
    }
}
