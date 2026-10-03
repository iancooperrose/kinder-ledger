package kinderledger.api.ledger

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import tools.jackson.databind.json.JsonMapper

/** Records load, commit, push, backup and job outcomes (`system_event`, plan §3). */
@Component
class SystemEvents(private val jdbc: JdbcClient, private val json: JsonMapper) {

    fun record(kind: String, outcome: String, message: String, details: Map<String, Any?> = emptyMap()) {
        jdbc.sql("insert into system_event (kind, outcome, message, details) values (?, ?, ?, ?::jsonb)")
            .params(kind, outcome, message, json.writeValueAsString(details))
            .update()
    }
}
