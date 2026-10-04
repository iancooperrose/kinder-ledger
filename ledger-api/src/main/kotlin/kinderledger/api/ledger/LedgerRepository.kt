package kinderledger.api.ledger

import kinderledger.domain.AccountType
import kinderledger.domain.Kind
import kinderledger.domain.LedgerRow
import kinderledger.domain.Money
import kinderledger.domain.Owner
import kinderledger.domain.Status
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.Date
import java.sql.ResultSet
import java.util.UUID

/** The `ledger_transaction` table: the working copy of the CSV (D-28). */
@Repository
class LedgerRepository(private val jdbc: JdbcClient, private val jdbcTemplate: JdbcTemplate) {

    /** Replaces every row; call inside a transaction so a failure leaves the previous rows in place. */
    fun replaceAll(rows: List<LedgerRow>) {
        jdbc.sql("truncate ledger_transaction").update()
        jdbcTemplate.batchUpdate(
            """
            insert into ledger_transaction (id, seq, date, description, amount, balance, owner_id, type, kind, rate, status)
            values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
            rows.withIndex().toList(),
            1000,
        ) { ps, (seq, row) ->
            ps.setObject(1, row.id)
            ps.setInt(2, seq)
            ps.setDate(3, Date.valueOf(row.date))
            ps.setString(4, row.description)
            ps.setBigDecimal(5, row.amount.value)
            ps.setBigDecimal(6, row.balance.value)
            ps.setString(7, row.owner.slug)
            ps.setString(8, row.type.code)
            ps.setString(9, row.kind.code)
            ps.setBigDecimal(10, row.rate)
            ps.setString(11, row.status.code)
        }
    }

    /** All rows in file order. */
    fun findAll(): List<LedgerRow> =
        jdbc.sql("select * from ledger_transaction order by seq").query { rs, _ -> mapLedgerRow(rs) }.list()

    fun count(): Long = jdbc.sql("select count(*) from ledger_transaction").query(Long::class.java).single()
}

/** Maps a `ledger_transaction` row. */
fun mapLedgerRow(rs: ResultSet) = LedgerRow(
    id = rs.getObject("id", UUID::class.java),
    date = rs.getDate("date").toLocalDate(),
    description = rs.getString("description"),
    amount = Money.of(rs.getBigDecimal("amount")),
    balance = Money.of(rs.getBigDecimal("balance")),
    owner = Owner.bySlug(rs.getString("owner_id"))!!,
    type = AccountType.byCode(rs.getString("type"))!!,
    kind = Kind.byCode(rs.getString("kind"))!!,
    rate = rs.getBigDecimal("rate"),
    status = Status.byCode(rs.getString("status"))!!,
)

/** Database and API code for an account type ('spending' / 'savings'). */
val AccountType.code: String get() = name.lowercase()

fun AccountType.Companion.byCode(code: String) = AccountType.entries.firstOrNull { it.code == code }
