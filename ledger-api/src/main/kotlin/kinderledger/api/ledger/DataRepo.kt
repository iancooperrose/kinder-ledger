package kinderledger.api.ledger

import org.eclipse.jgit.api.Git
import org.eclipse.jgit.lib.PersonIdent
import org.eclipse.jgit.transport.RefSpec
import org.eclipse.jgit.transport.RemoteRefUpdate
import org.eclipse.jgit.transport.SshTransport
import org.eclipse.jgit.transport.sshd.SshdSessionFactory
import org.eclipse.jgit.transport.sshd.SshdSessionFactoryBuilder
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Component
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/** Published after every commit to the data repo, so it can be pushed (D-41). */
data class DataCommitted(val commit: String)

/** The data repo (D-41). The API commits the ledger after every change, and the backups nightly; then it pushes. */
@Component
class DataRepo(private val properties: LedgerProperties, private val publisher: ApplicationEventPublisher) {

    private fun open(): Git = Git.open(properties.dataDir.toFile())

    /** SSH config and first-use known_hosts, kept for the life of the process. */
    private val sshDir: Path by lazy { Files.createTempDirectory("kinder-ledger-ssh") }

    fun head(): String? = open().use { git -> git.repository.resolve("HEAD")?.name }

    data class CommitInfo(val id: String, val message: String, val at: java.time.Instant, val author: String)

    fun lastCommit(): CommitInfo? = open().use { git ->
        if (git.repository.resolve("HEAD") == null) return null
        git.log().setMaxCount(1).call().firstOrNull()?.let {
            CommitInfo(it.name, it.shortMessage, java.time.Instant.ofEpochSecond(it.commitTime.toLong()), it.authorIdent.name)
        }
    }

    /** @throws org.eclipse.jgit.errors.RepositoryNotFoundException if the data dir isn't a git repo. */
    fun requireRepo() {
        open().close()
    }

    /** Commits the ledger file and returns the new commit id. */
    fun commitLedger(message: String, author: String = API_AUTHOR): String = open().use { git ->
        git.add().addFilepattern(properties.csvFile).call()
        commit(git, message, author)
    }

    /**
     * Commits new, changed and pruned files under `backups/` (plan Phase 9). Returns null if nothing changed.
     * Call it under the writer lock, since a commit takes the whole index.
     */
    fun commitBackups(message: String): String? = open().use { git ->
        git.add().addFilepattern(BACKUPS).call()
        git.add().setUpdate(true).addFilepattern(BACKUPS).call() // stages deletions (pruned dumps)
        val status = git.status().addPath(BACKUPS).call()
        if (status.added.isEmpty() && status.changed.isEmpty() && status.removed.isEmpty()) return null
        commit(git, message, API_AUTHOR)
    }

    private fun commit(git: Git, message: String, author: String): String {
        val ident = PersonIdent(author, "$author@kinder-ledger.local")
        val id = git.commit().setMessage(message).setAuthor(ident).setCommitter(API_IDENT).call().name
        publisher.publishEvent(DataCommitted(id))
        return id
    }

    /**
     * Pushes the current branch to [DataRepoProperties.remote] (SSH or `file://`).
     * @throws IllegalStateException if the remote refused the update.
     */
    fun push(remote: DataRepoProperties): String = open().use { git ->
        val branch = git.repository.fullBranch
        val factory = sshFactory(remote)
        try {
            val results = git.push()
                .setRemote(remote.remote)
                .setRefSpecs(RefSpec("$branch:$branch"))
                .setTransportConfigCallback { (it as? SshTransport)?.sshSessionFactory = factory }
                .call()
            val updates = results.flatMap { it.remoteUpdates }
            val refused = updates.filter { it.status !in setOf(RemoteRefUpdate.Status.OK, RemoteRefUpdate.Status.UP_TO_DATE) }
            check(refused.isEmpty()) { refused.joinToString { "${it.remoteName}: ${it.status}${it.message?.let { m -> " ($m)" } ?: ""}" } }
            updates.joinToString { "${it.remoteName} ${it.status.name.lowercase()}" }
        } finally {
            factory.close()
        }
    }

    /**
     * An SSH client with its own config, so the container's (absent) `~/.ssh` doesn't matter.
     * With a known_hosts file the host key must match; without one it's trusted on first use (R-25).
     */
    private fun sshFactory(remote: DataRepoProperties): SshdSessionFactory {
        val dir = sshDir
        val key = remote.sshKey.takeIf { it.isNotBlank() }?.let(Path::of)?.takeIf { it.isRegularFile() && it.readText().isNotBlank() }
        val knownHosts = remote.knownHosts.takeIf { it.isNotBlank() }?.let(Path::of)?.takeIf { it.isRegularFile() && it.readText().isNotBlank() }
        val config = buildString {
            appendLine("Host *")
            key?.let { appendLine("  IdentityFile \"$it\""); appendLine("  IdentitiesOnly yes") }
            appendLine("  UserKnownHostsFile \"${knownHosts ?: dir.resolve("known_hosts")}\"")
            appendLine("  StrictHostKeyChecking ${if (knownHosts != null) "yes" else "accept-new"}")
        }
        Files.writeString(dir.resolve("config"), config)
        return SshdSessionFactoryBuilder()
            .setHomeDirectory(dir.toFile())
            .setSshDirectory(dir.toFile())
            .build(null)
    }

    companion object {
        const val API_AUTHOR = "kinder-ledger-api"
        const val BACKUPS = "backups"
        private val API_IDENT = PersonIdent(API_AUTHOR, "$API_AUTHOR@kinder-ledger.local")
    }
}
