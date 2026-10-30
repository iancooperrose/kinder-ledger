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
    val dataRepo: DataRepoProperties = DataRepoProperties(),
) {
    val csvPath: Path get() = dataDir.resolve(csvFile)
}

/** Where the data repo is pushed (D-41, plan Phase 9). An empty [remote] means "don't push". */
data class DataRepoProperties(
    /** e.g. `git@github.com:owner/kinder-ledger-data.git`, or a `file://` URL. */
    val remote: String = "",
    /** Private key file for SSH remotes (a deploy key, R-25). Missing or empty = none. */
    val sshKey: String = "",
    /** known_hosts for SSH remotes. Blank = trust the host key on first use, for the life of the process. */
    val knownHosts: String = "",
) {
    val enabled get() = remote.isNotBlank()
}
