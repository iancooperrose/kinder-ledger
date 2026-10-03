package kinderledger.domain

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** ops/init-data-repo.sh creates the data repo once, then refuses (R-20, D-41). */
class InitDataRepoScriptTest {

    private fun run(vararg args: String): Pair<Int, String> {
        val p = ProcessBuilder(*args).directory(TestSupport.root.toFile()).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        return p.waitFor() to out
    }

    @Test
    fun `creates a data repo with one commit, then refuses to run again`(@TempDir tmp: Path) {
        val data = tmp.resolve("data")
        val script = TestSupport.root.resolve("ops/init-data-repo.sh").toString()

        val (code, out) = run(script, data.toString())
        code shouldBe 0
        out shouldContain "3857 rows"
        Files.mismatch(data.resolve("kinder-ledger.csv"), TestSupport.seed) shouldBe -1L
        run("git", "-C", data.toString(), "rev-list", "--count", "HEAD").second.trim() shouldBe "1"
        run("git", "-C", data.toString(), "status", "--porcelain").second shouldBe ""
        Files.readString(data.resolve(".gitattributes")) shouldContain "*.csv -text"

        val (again, msg) = run(script, data.toString())
        again shouldBe 1
        msg shouldContain "refusing"
    }
}
