package kinderledger.api.allowance

import kinderledger.domain.AllowanceMode
import kinderledger.domain.Owner
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.time.LocalDate

@Repository
class SettingsRepository(private val jdbc: JdbcClient) {
    fun get(key: String): String? =
        jdbc.sql("select value from setting where key = ?").param(key).query { rs, _ -> rs.getString(1) }.optional().orElse(null)

    /** Sundays after this date are the app's to post (D-44); the seed holds everything up to it. */
    fun catchUpAfter(): LocalDate = LocalDate.parse(get(CATCH_UP_AFTER) ?: error("setting $CATCH_UP_AFTER is missing"))

    companion object {
        const val CATCH_UP_AFTER = "allowance_catch_up_after"
    }
}

data class AllowanceOverride(val owner: Owner, val sunday: LocalDate, val mode: AllowanceMode, val reason: String, val createdBy: String)

/** `allowance_override`: one row per withheld Sunday (D-22, D-46). FULL is never stored. */
@Repository
class OverrideRepository(private val jdbc: JdbcClient) {

    fun find(owner: Owner, sunday: LocalDate): AllowanceOverride? =
        jdbc.sql("select * from allowance_override where owner_id = ? and sunday = ?").params(owner.slug, sunday)
            .query { rs, _ -> map(rs) }.optional().orElse(null)

    fun forSunday(sunday: LocalDate): Map<Owner, AllowanceMode> =
        jdbc.sql("select * from allowance_override where sunday = ?").param(sunday).query { rs, _ -> map(rs) }.list()
            .associate { it.owner to it.mode }

    fun between(owner: Owner, from: LocalDate, to: LocalDate): Map<LocalDate, AllowanceOverride> =
        jdbc.sql("select * from allowance_override where owner_id = ? and sunday between ? and ?").params(owner.slug, from, to)
            .query { rs, _ -> map(rs) }.list().associateBy { it.sunday }

    fun upsert(o: AllowanceOverride) {
        jdbc.sql(
            """
            insert into allowance_override (owner_id, sunday, mode, reason, created_by) values (?, ?, ?, ?, ?)
            on conflict (owner_id, sunday) do update set mode = excluded.mode, reason = excluded.reason,
                created_by = excluded.created_by, created_at = now()
            """.trimIndent(),
        ).params(o.owner.slug, o.sunday, o.mode.code, o.reason, o.createdBy).update()
    }

    fun delete(owner: Owner, sunday: LocalDate) {
        jdbc.sql("delete from allowance_override where owner_id = ? and sunday = ?").params(owner.slug, sunday).update()
    }

    private fun map(rs: java.sql.ResultSet) = AllowanceOverride(
        Owner.bySlug(rs.getString("owner_id"))!!,
        rs.getDate("sunday").toLocalDate(),
        AllowanceMode.byCode(rs.getString("mode"))!!,
        rs.getString("reason"),
        rs.getString("created_by"),
    )
}
