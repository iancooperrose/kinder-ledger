package kinderledger.api

import org.eclipse.jgit.api.Git
import org.eclipse.jgit.lib.PersonIdent
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.boot.web.server.context.WebServerApplicationContext
import org.springframework.context.ConfigurableApplicationContext
import org.testcontainers.postgresql.PostgreSQLContainer
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager

/**
 * Starts and restarts the real API against one shared PostgreSQL 18 container and a temp data repo,
 * so tests exercise the startup load exactly as a restart does (plan Phase 2).
 */
object ApiHarness {

    val root: Path = Path.of(System.getProperty("kinderledger.root") ?: error("kinderledger.root not set"))
    val seed: Path = root.resolve("wip/export/kinder-ledger.csv")

    const val JWT_SECRET = "test-only-jwt-secret-0123456789abcdef"
    const val ADMIN_INITIAL_PASSWORD = "admin-initial-pw"

    val postgres: PostgreSQLContainer by lazy { PostgreSQLContainer("postgres:18").also { it.start() } }

    private val http = HttpClient.newHttpClient()

    /** Drops and recreates the public schema so each test starts from an empty database. */
    fun resetDatabase() {
        DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password).use { c ->
            c.createStatement().use { it.execute("drop schema public cascade; create schema public") }
        }
    }

    /** Creates a data repo like ops/init-data-repo.sh: the seed (or [csv]) committed once. */
    fun createDataRepo(dir: Path, csv: String = Files.readString(seed)): Path {
        Files.createDirectories(dir)
        Files.writeString(dir.resolve("kinder-ledger.csv"), csv)
        Files.writeString(dir.resolve(".gitattributes"), "*.csv -text\n")
        Git.init().setDirectory(dir.toFile()).setInitialBranch("main").call().use { git ->
            git.add().addFilepattern(".").call()
            git.commit().setMessage("seed").setAuthor(PersonIdent("test", "test@localhost")).setCommitter(PersonIdent("test", "test@localhost")).call()
        }
        return dir
    }

    /** Settings are passed as command-line args so they override application.yaml, as in production. */
    fun start(dataDir: Path, vararg extra: Pair<String, Any>): ConfigurableApplicationContext {
        val args = mapOf(
            "spring.datasource.url" to postgres.jdbcUrl,
            "spring.datasource.username" to postgres.username,
            "spring.datasource.password" to postgres.password,
            "ledger.data-dir" to dataDir.toString(),
            "server.port" to 0,
            "spring.main.banner-mode" to "off",
            "ledger.auth.jwt-secret" to JWT_SECRET,
            "ledger.auth.admin-initial-password" to ADMIN_INITIAL_PASSWORD,
            // Deterministic "today" (the seed cutoff); tests move it with AdjustableClock. No background jobs.
            "ledger.clock.fixed" to "2026-10-03T12:00",
            "ledger.scheduling.enabled" to false,
        ) + extra
        return SpringApplicationBuilder(LedgerApiApplication::class.java).run(*args.map { (k, v) -> "--$k=$v" }.toTypedArray())
    }

    fun <T> withApi(dataDir: Path, block: (ConfigurableApplicationContext) -> T): T = start(dataDir).use(block)

    fun get(context: ConfigurableApplicationContext, path: String): HttpResponse<String> {
        val port = (context as WebServerApplicationContext).webServer!!.port
        return http.send(HttpRequest.newBuilder(URI("http://localhost:$port$path")).build(), HttpResponse.BodyHandlers.ofString())
    }

    fun commitCount(dir: Path): Int = Git.open(dir.toFile()).use { git -> git.log().call().count() }

    fun lastCommitMessage(dir: Path): String = Git.open(dir.toFile()).use { git -> git.log().setMaxCount(1).call().single().fullMessage }

    fun head(dir: Path): String = Git.open(dir.toFile()).use { git -> git.repository.resolve("HEAD").name }

    fun isClean(dir: Path): Boolean = Git.open(dir.toFile()).use { git -> git.status().call().isClean }
}
