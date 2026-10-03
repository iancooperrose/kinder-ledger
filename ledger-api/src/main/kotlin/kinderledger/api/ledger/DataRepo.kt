package kinderledger.api.ledger

import org.eclipse.jgit.api.Git
import org.eclipse.jgit.lib.PersonIdent
import org.springframework.stereotype.Component

/** The data repo (D-41). The API commits the ledger after every change; push comes in Phase 9. */
@Component
class DataRepo(private val properties: LedgerProperties) {

    private fun open(): Git = Git.open(properties.dataDir.toFile())

    fun head(): String? = open().use { git -> git.repository.resolve("HEAD")?.name }

    /** @throws org.eclipse.jgit.errors.RepositoryNotFoundException if the data dir isn't a git repo. */
    fun requireRepo() {
        open().close()
    }

    /** Commits the ledger file and returns the new commit id. */
    fun commitLedger(message: String, author: String = API_AUTHOR): String = open().use { git ->
        git.add().addFilepattern(properties.csvFile).call()
        val ident = PersonIdent(author, "$author@kinder-ledger.local")
        git.commit().setMessage(message).setAuthor(ident).setCommitter(API_IDENT).call().name
    }

    companion object {
        const val API_AUTHOR = "kinder-ledger-api"
        private val API_IDENT = PersonIdent(API_AUTHOR, "$API_AUTHOR@kinder-ledger.local")
    }
}
