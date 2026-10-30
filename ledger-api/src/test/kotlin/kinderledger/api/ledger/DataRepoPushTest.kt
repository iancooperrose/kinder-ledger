package kinderledger.api.ledger

import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kinderledger.api.ApiHarness
import kinderledger.api.admin.TransactionService
import kinderledger.domain.AccountType.SPENDING
import kinderledger.domain.Kind
import kinderledger.domain.Money
import kinderledger.domain.Owner.ELIZABETH
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.lib.PersonIdent
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.treewalk.TreeWalk
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.jdbc.core.simple.JdbcClient
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate

/** Data-repo push after every commit, the hourly retry, and the nightly backups commit (plan Phase 9). */
class DataRepoPushTest {

    @TempDir
    lateinit var tmp: Path
    private lateinit var data: Path
    private var ctx: ConfigurableApplicationContext? = null
    private val api get() = ctx!!

    @BeforeEach
    fun repo() {
        ApiHarness.resetDatabase()
        data = ApiHarness.createDataRepo(tmp.resolve("data"))
    }

    @AfterEach
    fun stop() {
        ctx?.close()
    }

    private fun start(remote: String) {
        ctx = ApiHarness.start(data, "ledger.data-repo.remote" to remote)
    }

    private fun bare(name: String = "remote.git"): Path =
        tmp.resolve(name).also { Git.init().setBare(true).setDirectory(it.toFile()).setInitialBranch("main").call().close() }

    private fun headOf(repo: Path): String? = Git.open(repo.toFile()).use { it.repository.resolve("refs/heads/main")?.name }

    private fun deposit(description: String = "Gift (push test)") =
        api.getBean(TransactionService::class.java).create("ian", ELIZABETH, SPENDING, LocalDate.parse("2026-10-03"), description, Money.of("5.00"), Kind.DEPOSIT, false)

    private fun events(kind: String): List<Pair<String, String>> =
        api.getBean(JdbcClient::class.java).sql("select outcome, message from system_event where kind = ? order by id").param(kind)
            .query { rs, _ -> rs.getString(1) to rs.getString(2) }.list()

    @Test
    fun `every commit is pushed to the remote in the background`() {
        val remote = bare()
        start(remote.toUri().toString())
        deposit()
        eventually { headOf(remote) shouldBe ApiHarness.head(data) }
        deposit("Second gift")
        eventually { headOf(remote) shouldBe ApiHarness.head(data) }
    }

    @Test
    fun `a failed push doesn't fail the write, is recorded, and the retry pushes everything`() {
        val missing = tmp.resolve("not-yet.git")
        start(missing.toUri().toString())
        val result = deposit()
        result.dataCommit.shouldNotBeNull()
        val pusher = api.getBean(DataRepoPusher::class.java)
        eventually { pusher.lastFailed shouldBe true }
        events("push").map { it.first } shouldContain "failed"

        bare("not-yet.git")
        pusher.pushNow() shouldBe true // what the hourly retry does
        headOf(missing) shouldBe ApiHarness.head(data)
        pusher.lastFailed shouldBe false
        events("push").last().first shouldBe "ok"
    }

    @Test
    fun `a rejected push (remote has diverged) is a failure, not silently ignored`() {
        val remote = bare()
        // Someone else pushed an unrelated history.
        val other = tmp.resolve("other")
        Git.init().setDirectory(other.toFile()).setInitialBranch("main").call().use { git ->
            Files.writeString(other.resolve("x.txt"), "x")
            git.add().addFilepattern("x.txt").call()
            git.commit().setMessage("other").setAuthor(PersonIdent("o", "o@localhost")).setCommitter(PersonIdent("o", "o@localhost")).call()
            git.push().setRemote(remote.toUri().toString()).add("main").call()
        }
        start(remote.toUri().toString())
        api.getBean(DataRepoPusher::class.java).pushNow() shouldBe false
        events("push").last().second.contains("REJECTED") shouldBe true
    }

    @Test
    fun `with no remote, push is skipped with a single warning`() {
        start("")
        deposit()
        deposit("Second gift")
        events("push") shouldContainExactly listOf("warning" to "DATA_REPO_REMOTE is not set; the data repo is not pushed")
    }

    @Test
    fun `nightly backups commit adds new dumps and removes pruned ones, then pushes`() {
        val remote = bare()
        start(remote.toUri().toString())
        val committer = api.getBean(BackupCommitter::class.java)
        val backups = Files.createDirectories(data.resolve("backups"))
        Files.writeString(backups.resolve("kinder-ledger-2026-10-02.sql"), "-- dump 1\n")
        Files.writeString(backups.resolve("kinder-ledger-2026-10-02-users.csv"), "username,role,owner_id,enabled\n")

        committer.commit().shouldNotBeNull()
        ApiHarness.lastCommitMessage(data) shouldBe "backups 2026-10-03"
        files(data) shouldContain "backups/kinder-ledger-2026-10-02.sql"
        ApiHarness.isClean(data) shouldBe true
        eventually { headOf(remote) shouldBe ApiHarness.head(data) }

        committer.commit().shouldBeNull() // nothing new

        Files.delete(backups.resolve("kinder-ledger-2026-10-02.sql")) // pruned by backup.sh
        committer.commit().shouldNotBeNull()
        files(data) shouldNotContain "backups/kinder-ledger-2026-10-02.sql"
        files(data) shouldContain "kinder-ledger.csv"
    }

    /** Push runs on a background thread: retry [assertion] for up to 10 s. */
    private fun eventually(assertion: () -> Unit) {
        val deadline = System.nanoTime() + 10_000_000_000
        while (true) {
            try {
                return assertion()
            } catch (e: AssertionError) {
                if (System.nanoTime() > deadline) throw e
                Thread.sleep(50)
            }
        }
    }

    private fun files(repo: Path): List<String> = Git.open(repo.toFile()).use { git ->
        RevWalk(git.repository).use { walk ->
            val tree = walk.parseCommit(git.repository.resolve("HEAD")).tree
            TreeWalk(git.repository).use { tw ->
                tw.addTree(tree)
                tw.isRecursive = true
                buildList { while (tw.next()) add(tw.pathString) }
            }
        }
    }
}
