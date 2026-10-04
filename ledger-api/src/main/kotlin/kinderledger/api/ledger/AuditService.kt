package kinderledger.api.ledger

import kinderledger.domain.LedgerRow
import kinderledger.domain.Owner
import kinderledger.domain.csv.CsvLedgerCodec
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import tools.jackson.databind.json.JsonMapper
import java.util.UUID

/** Edit history: who changed what, when, with before and after values (recommendation 14). */
@Component
class AuditService(private val jdbc: JdbcClient, private val json: JsonMapper) {

    /** Records one event and returns its id. Rows are stored with the CSV v2 column names. */
    fun record(username: String, action: String, owner: Owner?, txnId: UUID?, before: LedgerRow?, after: LedgerRow?): Long =
        jdbc.sql(
            """
            insert into audit_event (username, action, txn_id, owner_id, before, after)
            values (?, ?, ?, ?, ?::jsonb, ?::jsonb) returning id
            """.trimIndent(),
        )
            .params(listOf(username, action, txnId, owner?.slug, before?.let(::toJson), after?.let(::toJson)))
            .query(Long::class.java)
            .single()

    /** Records an event whose before/after are already JSON (e.g. user changes; never password hashes). */
    fun recordRaw(username: String, action: String, owner: Owner?, txnId: UUID?, before: String?, after: String?): Long =
        jdbc.sql("insert into audit_event (username, action, txn_id, owner_id, before, after) values (?, ?, ?, ?, ?::jsonb, ?::jsonb) returning id")
            .params(listOf(username, action, txnId, owner?.slug, before, after))
            .query(Long::class.java)
            .single()

    fun setDataCommit(ids: List<Long>, commit: String) {
        if (ids.isEmpty()) return
        jdbc.sql("update audit_event set data_commit = :commit where id in (:ids)")
            .param("commit", commit)
            .param("ids", ids)
            .update()
    }

    private fun toJson(row: LedgerRow): String =
        json.writeValueAsString(CsvLedgerCodec.V2_HEADER.zip(CsvLedgerCodec.fields(row)).toMap())
}
