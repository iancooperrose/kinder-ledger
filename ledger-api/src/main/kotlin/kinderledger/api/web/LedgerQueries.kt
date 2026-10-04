package kinderledger.api.web

import kinderledger.api.auth.Scope
import kinderledger.api.ledger.code
import kinderledger.api.ledger.mapLedgerRow
import kinderledger.domain.AccountType
import kinderledger.domain.Kind
import kinderledger.domain.LedgerRow
import kinderledger.domain.Money
import kinderledger.domain.Owner
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.UUID

data class TransactionFilter(
    val owner: Owner? = null,
    val type: AccountType? = null,
    val from: LocalDate? = null,
    val to: LocalDate? = null,
    val kind: Kind? = null,
    val q: String? = null,
    val includeVoid: Boolean = false,
    val page: Int = 0,
    val size: Int = 50,
    val descending: Boolean = true,
)

data class Page<T>(val items: List<T>, val page: Int, val size: Int, val total: Long)
data class AccountBalance(val owner: Owner, val type: AccountType, val balance: Money)
data class AuditEventRow(
    val id: Long,
    val at: OffsetDateTime,
    val username: String,
    val action: String,
    val txnId: UUID?,
    val owner: Owner?,
    val before: JsonNode?,
    val after: JsonNode?,
    val dataCommit: String?,
)
data class OverrideRow(val owner: Owner, val sunday: LocalDate, val mode: String, val reason: String, val createdBy: String, val createdAt: OffsetDateTime)
data class AuditFilter(val owner: Owner? = null, val from: OffsetDateTime? = null, val to: OffsetDateTime? = null, val action: String? = null)

/**
 * Read queries. Every method takes the caller's [Scope], so a READ_OWN user's queries are always limited
 * to their child (D-32): there's no unscoped variant to call by mistake.
 */
@Repository
class LedgerQueries(private val jdbc: JdbcClient, private val json: JsonMapper) {

    private class Where(scope: Scope, ownerColumn: String) {
        val clauses = mutableListOf<String>()
        val params = mutableMapOf<String, Any>()

        init {
            if (scope is Scope.OwnerOnly) add("$ownerColumn = :scopeOwner", "scopeOwner", scope.owner.slug)
        }

        fun add(clause: String, name: String? = null, value: Any? = null) {
            clauses += clause
            if (name != null && value != null) params[name] = value
        }

        override fun toString() = if (clauses.isEmpty()) "" else "where " + clauses.joinToString(" and ")
    }

    fun children(scope: Scope): List<Owner> {
        val w = Where(scope, "id")
        return jdbc.sql("select id from child $w order by sort_order").params(w.params).query { rs, _ -> Owner.bySlug(rs.getString("id"))!! }.list()
    }

    fun transactions(scope: Scope, f: TransactionFilter): Page<LedgerRow> {
        val w = Where(scope, "owner_id")
        f.owner?.let { w.add("owner_id = :owner", "owner", it.slug) }
        f.type?.let { w.add("type = :type", "type", it.code) }
        f.from?.let { w.add("date >= :from", "from", it) }
        f.to?.let { w.add("date <= :to", "to", it) }
        f.kind?.let { w.add("kind = :kind", "kind", it.code) }
        f.q?.takeIf { it.isNotBlank() }?.let { w.add("description ilike :q", "q", "%" + escapeLike(it.trim()) + "%") }
        if (!f.includeVoid) w.add("status = 'posted'")
        val total = jdbc.sql("select count(*) from ledger_transaction $w").params(w.params).query(Long::class.java).single()
        val items = jdbc.sql("select * from ledger_transaction $w order by seq ${if (f.descending) "desc" else "asc"} limit :limit offset :offset")
            .params(w.params + mapOf("limit" to f.size, "offset" to f.page.toLong() * f.size))
            .query { rs, _ -> mapLedgerRow(rs) }
            .list()
        return Page(items, f.page, f.size, total)
    }

    /** Rows for export, in file order, unpaged (admin only, D-38). */
    fun export(f: TransactionFilter): List<LedgerRow> {
        val w = Where(Scope.All, "owner_id")
        f.owner?.let { w.add("owner_id = :owner", "owner", it.slug) }
        f.type?.let { w.add("type = :type", "type", it.code) }
        f.from?.let { w.add("date >= :from", "from", it) }
        f.to?.let { w.add("date <= :to", "to", it) }
        f.kind?.let { w.add("kind = :kind", "kind", it.code) }
        if (!f.includeVoid) w.add("status = 'posted'")
        return jdbc.sql("select * from ledger_transaction $w order by seq").params(w.params).query { rs, _ -> mapLedgerRow(rs) }.list()
    }

    data class SystemEventRow(val at: OffsetDateTime, val kind: String, val outcome: String, val message: String)

    fun recentEvents(limit: Int, problemsOnly: Boolean): List<SystemEventRow> =
        jdbc.sql("select * from system_event ${if (problemsOnly) "where outcome <> 'ok'" else ""} order by id desc limit :limit")
            .param("limit", limit)
            .query { rs, _ -> SystemEventRow(rs.getObject("at", OffsetDateTime::class.java), rs.getString("kind"), rs.getString("outcome"), rs.getString("message")) }
            .list()

    fun transaction(scope: Scope, id: UUID): LedgerRow? {
        val w = Where(scope, "owner_id")
        w.add("id = :id", "id", id)
        return jdbc.sql("select * from ledger_transaction $w").params(w.params).query { rs, _ -> mapLedgerRow(rs) }.optional().orElse(null)
    }

    /** Balance of each account in scope, counting posted rows dated on or before [asOf]. */
    fun balances(scope: Scope, asOf: LocalDate): List<AccountBalance> {
        val w = Where(scope, "c.id")
        return jdbc.sql(
            """
            select c.id as owner_id, t.type, coalesce(sum(l.amount) filter (where l.status = 'posted' and l.date <= :asOf), 0) as balance
            from child c
            cross join (values ('spending', 1), ('savings', 2)) as t(type, ord)
            left join ledger_transaction l on l.owner_id = c.id and l.type = t.type
            $w
            group by c.id, c.sort_order, t.type, t.ord
            order by c.sort_order, t.ord
            """.trimIndent(),
        )
            .params(w.params + mapOf("asOf" to asOf))
            .query { rs, _ ->
                AccountBalance(
                    Owner.bySlug(rs.getString("owner_id"))!!,
                    AccountType.entries.single { it.code == rs.getString("type") },
                    Money.of(rs.getBigDecimal("balance")),
                )
            }
            .list()
    }

    fun history(txnId: UUID): List<AuditEventRow> =
        jdbc.sql("select * from audit_event where txn_id = :id order by id").param("id", txnId).query { rs, _ -> auditRow(rs) }.list()

    /** Only the admin sees events not tied to a child (user and setting changes). */
    fun auditEvents(scope: Scope, isAdmin: Boolean, f: AuditFilter, limit: Int = 500): List<AuditEventRow> {
        val w = Where(scope, "owner_id")
        if (!isAdmin) w.add("owner_id is not null")
        f.owner?.let { w.add("owner_id = :owner", "owner", it.slug) }
        f.from?.let { w.add("at >= :from", "from", it) }
        f.to?.let { w.add("at < :to", "to", it) }
        f.action?.let { w.add("action = :action", "action", it) }
        return jdbc.sql("select * from audit_event $w order by id desc limit :limit")
            .params(w.params + mapOf("limit" to limit))
            .query { rs, _ -> auditRow(rs) }
            .list()
    }

    fun overrides(owner: Owner, from: LocalDate?, to: LocalDate?): List<OverrideRow> {
        val w = Where(Scope.OwnerOnly(owner), "owner_id")
        from?.let { w.add("sunday >= :from", "from", it) }
        to?.let { w.add("sunday <= :to", "to", it) }
        return jdbc.sql("select * from allowance_override $w order by sunday").params(w.params)
            .query { rs, _ ->
                OverrideRow(owner, rs.getDate("sunday").toLocalDate(), rs.getString("mode"), rs.getString("reason"), rs.getString("created_by"), rs.getObject("created_at", OffsetDateTime::class.java))
            }
            .list()
    }

    private fun auditRow(rs: java.sql.ResultSet) = AuditEventRow(
        id = rs.getLong("id"),
        at = rs.getObject("at", OffsetDateTime::class.java),
        username = rs.getString("username"),
        action = rs.getString("action"),
        txnId = rs.getObject("txn_id", UUID::class.java),
        owner = rs.getString("owner_id")?.let { Owner.bySlug(it) },
        before = rs.getString("before")?.let { json.readTree(it) },
        after = rs.getString("after")?.let { json.readTree(it) },
        dataCommit = rs.getString("data_commit"),
    )

    private fun escapeLike(text: String) = text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
}
