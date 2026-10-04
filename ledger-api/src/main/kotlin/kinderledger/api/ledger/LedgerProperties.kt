package kinderledger.api.ledger

import org.springframework.boot.context.properties.ConfigurationProperties
import java.nio.file.Path
import java.time.ZoneId

/** `ledger.*` settings (plan Phase 2). */
@ConfigurationProperties("ledger")
data class LedgerProperties(
    /** The data repo (D-41): a git working tree holding [csvFile]. */
    val dataDir: Path,
    val csvFile: String = "kinder-ledger.csv",
    /** Zone for scheduling and "today" (D-53). */
    val zone: ZoneId = ZoneId.of("America/New_York"),
    /** Run allowance/interest catch-up after the startup load (plan §4.4; held for the first go-live start). */
    val catchUpOnStart: Boolean = true,
) {
    val csvPath: Path get() = dataDir.resolve(csvFile)
}
