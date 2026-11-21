package kinderledger.api.ops

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.eclipse.jgit.api.Git
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path

class InitDataRepoTest {
    @TempDir
    lateinit var dir: Path

    private val seed = "id,date,description,amount,balance,owner,type,kind,rate,status\r\n" +
        "0b0f6a52-6f6e-4a42-9f0e-1c2d3e4f5a6b,2026-01-04,Allowance,15.00,15.00,Connor Bouchard,Spending,allowance,,posted\r\n"

    private class Result(val code: Int, val out: String, val err: String)

    private fun init(vararg args: String, stdin: ByteArray = ByteArray(0)): Result {
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        val code = InitDataRepo.run(
            args.toList(), ByteArrayInputStream(stdin), PrintStream(out), PrintStream(err), dir,
        )
        return Result(code, out.toString(), err.toString())
    }

    @Test
    fun `seed from stdin is kept byte for byte in one commit on main`() {
        val bytes = seed.toByteArray()
        val r = init("--seed", "-", stdin = bytes)
        r.code shouldBe 0
        r.out shouldContain "(1 rows, commit "
        Files.readAllBytes(dir.resolve("kinder-ledger.csv")).toList() shouldBe bytes.toList()
        Git.open(dir.toFile()).use { git ->
            git.repository.branch shouldBe "main"
            val log = git.log().call().toList()
            log.size shouldBe 1
            log[0].shortMessage shouldBe "seed from stdin (1 rows)"
        }
        Files.exists(dir.resolve("backups/.gitkeep")) shouldBe true
        Files.readString(dir.resolve(".gitattributes")) shouldBe "*.csv -text\n*.sql -text\n"
    }

    @Test
    fun `seed from a file names the file in the commit`() {
        val f = dir.resolveSibling("seed-${System.nanoTime()}.csv")
        try {
            Files.writeString(f, seed)
            init("--seed", f.toString()).code shouldBe 0
            Git.open(dir.toFile()).use { it.log().call().first().shortMessage shouldBe "seed from ${f.fileName} (1 rows)" }
        } finally {
            Files.deleteIfExists(f)
        }
    }

    @Test
    fun `refuses an existing git dir`() {
        Files.createDirectory(dir.resolve(".git"))
        val r = init("--empty")
        r.code shouldBe 1
        r.err shouldContain "refusing"
    }

    @Test
    fun `refuses an existing ledger file`() {
        Files.writeString(dir.resolve("kinder-ledger.csv"), "x")
        val r = init("--empty")
        r.code shouldBe 1
        Files.exists(dir.resolve(".git")) shouldBe false
    }

    @Test
    fun `empty gives a header only v2 file`() {
        init("--empty").code shouldBe 0
        Files.readString(dir.resolve("kinder-ledger.csv")) shouldBe
            "id,date,description,amount,balance,owner,type,kind,rate,status\r\n"
        Git.open(dir.toFile()).use { it.log().call().first().shortMessage shouldBe "empty ledger" }
    }

    @Test
    fun `a bad header exits 1 and leaves no git dir`() {
        val r = init("--seed", "-", stdin = "nope,wrong\r\n".toByteArray())
        r.code shouldBe 1
        r.err shouldContain "header"
        Files.exists(dir.resolve(".git")) shouldBe false
        Files.exists(dir.resolve("kinder-ledger.csv")) shouldBe false
    }

    @Test
    fun `no arguments is a usage error`() {
        init().code shouldBe 2
        init("--seed").code shouldBe 2
    }
}
