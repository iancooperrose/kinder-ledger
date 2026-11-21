package kinderledger.api.ops

import kinderledger.api.ledger.DataRepo
import kinderledger.domain.LedgerFormatException
import kinderledger.domain.csv.LedgerFile
import kinderledger.domain.csv.CsvLedgerCodec
import org.eclipse.jgit.api.Git
import java.io.InputStream
import java.io.PrintStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * `init --seed <path|-> | --empty`: creates the data repo (D-41, R-20), replacing ops/init-data-repo.sh.
 * Plain Kotlin, no Spring. Exit codes: 0 ok, 1 refused or invalid, 2 usage.
 */
object InitDataRepo {
    private const val LEDGER = "kinder-ledger.csv"

    fun run(
        args: List<String>,
        stdin: InputStream = System.`in`,
        out: PrintStream = System.out,
        err: PrintStream = System.err,
        dataDir: Path = Path.of(System.getenv("LEDGER_DATA_DIR") ?: "/data"),
    ): Int {
        val seedArg: String?
        when {
            args == listOf("--empty") -> seedArg = null
            args.size == 2 && args[0] == "--seed" -> seedArg = args[1]
            else -> {
                err.println("usage: init --seed <path|-> | --empty   (data dir: LEDGER_DATA_DIR, default /data)")
                return 2
            }
        }

        if (Files.exists(dataDir.resolve(".git"))) {
            err.println("refusing: $dataDir/.git already exists; the data repo is the source of truth (R-20)")
            return 1
        }
        if (Files.exists(dataDir.resolve(LEDGER))) {
            err.println("refusing: $dataDir/$LEDGER already exists (R-20)")
            return 1
        }

        val bytes: ByteArray
        val source: String
        if (seedArg == null) {
            bytes = CsvLedgerCodec.write(emptyList()).toByteArray(StandardCharsets.UTF_8)
            source = "empty ledger"
        } else if (seedArg == "-") {
            bytes = stdin.readBytes()
            source = "stdin"
        } else {
            val file = Path.of(seedArg)
            if (!Files.isRegularFile(file)) {
                err.println("seed not found: $seedArg")
                return 1
            }
            bytes = Files.readAllBytes(file)
            source = file.fileName.toString()
        }

        val rows = try {
            when (val parsed = CsvLedgerCodec.read(String(bytes, StandardCharsets.UTF_8))) {
                is LedgerFile.V1 -> parsed.rows.size
                is LedgerFile.V2 -> parsed.rows.size
            }
        } catch (e: LedgerFormatException) {
            err.println("invalid seed: ${e.message}")
            return 1
        }
        val message = if (seedArg == null) "empty ledger" else "seed from $source ($rows rows)"

        Files.createDirectories(dataDir.resolve("backups"))
        Files.write(dataDir.resolve(LEDGER), bytes)
        // The ledger uses CRLF (RFC 4180); never let git rewrite line endings.
        Files.writeString(dataDir.resolve(".gitattributes"), "*.csv -text\n*.sql -text\n")
        Files.write(dataDir.resolve("backups/.gitkeep"), ByteArray(0))

        val id = Git.init().setDirectory(dataDir.toFile()).setInitialBranch("main").call().use { git ->
            git.add().addFilepattern(".gitattributes").addFilepattern(LEDGER).addFilepattern("backups/.gitkeep").call()
            git.commit().setMessage(message).setAuthor(DataRepo.API_IDENT).setCommitter(DataRepo.API_IDENT).call().name
        }
        out.println("data repo created at $dataDir ($rows rows, commit ${id.take(7)})")
        return 0
    }
}
