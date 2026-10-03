package kinderledger.api.ledger

import org.springframework.stereotype.Component
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.TRUNCATE_EXISTING
import java.nio.file.StandardOpenOption.WRITE
import java.security.MessageDigest
import java.util.HexFormat

/** Reads and atomically replaces the source-of-truth CSV (D-27, R-22). */
@Component
class LedgerFileStore(private val properties: LedgerProperties) {

    fun exists() = Files.isRegularFile(properties.csvPath)

    fun read(): String = Files.readString(properties.csvPath)

    /** Writes to a temp file in the same directory, fsyncs, then renames over the ledger in one step. */
    fun writeAtomically(text: String) {
        val target = properties.csvPath
        val temp = target.resolveSibling(".${target.fileName}.tmp")
        FileChannel.open(temp, CREATE, WRITE, TRUNCATE_EXISTING).use { channel ->
            channel.write(Charsets.UTF_8.encode(text))
            channel.force(true)
        }
        Files.move(temp, target, ATOMIC_MOVE, REPLACE_EXISTING)
    }

    companion object {
        fun sha256(text: String): String =
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)))
    }
}
