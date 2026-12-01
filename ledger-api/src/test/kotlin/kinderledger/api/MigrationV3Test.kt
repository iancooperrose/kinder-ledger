package kinderledger.api

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Test
import java.sql.Connection
import java.sql.DriverManager

/** V3 on a database that was running 1.0 (D-89, D-91, D-99, D-102). */
class MigrationV3Test {

    private fun flyway() = Flyway.configure()
        .dataSource(ApiHarness.postgres.jdbcUrl, ApiHarness.postgres.username, ApiHarness.postgres.password)
        .locations("classpath:db/migration")

    private fun <T> sql(block: (Connection) -> T): T =
        DriverManager.getConnection(ApiHarness.postgres.jdbcUrl, ApiHarness.postgres.username, ApiHarness.postgres.password).use(block)

    private fun query(text: String): List<List<String?>> = sql { c ->
        c.createStatement().use { st ->
            st.executeQuery(text).use { rs ->
                val rows = mutableListOf<List<String?>>()
                while (rs.next()) rows += (1..rs.metaData.columnCount).map { rs.getString(it) }
                rows
            }
        }
    }

    @Test
    fun `V3 moves the adults to CONTRIBUTOR, adds micah and nora without passwords, and makes pending temporary passwords single-use`() {
        ApiHarness.resetDatabase()
        flyway().target("2").load().migrate()
        // 1.0 state: kate has a temporary password she hasn't used; ian changed his.
        sql { c ->
            c.createStatement().use {
                it.execute("update app_user set password_hash = 'hash-kate', must_change_password = true where username = 'kate'")
                it.execute("update app_user set password_hash = 'hash-ian', must_change_password = false where username = 'ian'")
            }
        }
        flyway().load().migrate()

        query("select role, count(*) from app_user group by role order by role").associate { it[0] to it[1] } shouldBe
            mapOf("ADMIN" to "1", "CONTRIBUTOR" to "7", "READ_OWN" to "3")
        query("select role from app_user where username = 'ian'").single().single() shouldBe "ADMIN"
        query("select username from app_user where role = 'READ_OWN' order by username").map { it[0] } shouldBe listOf("connor", "coop", "kate")
        query("select username from app_user where role = 'CONTRIBUTOR' order by username").map { it[0] } shouldBe
            listOf("aimee", "kristin", "laurel", "matt", "micah", "michelle", "nora")

        query("select username, password_hash from app_user where username in ('micah', 'nora') order by username") shouldBe
            listOf(listOf("micah", null), listOf("nora", null))

        query("select password_single_use, password_issued_at is not null from app_user where username = 'kate'").single() shouldBe listOf("t", "t")
        query("select password_single_use, password_issued_at is null from app_user where username = 'ian'").single() shouldBe listOf("f", "t")
        query("select count(*) from app_user where password_single_use").single().single() shouldBe "1"

        query("select count(*) from app_user where email_enabled or slack_enabled or email is not null").single().single() shouldBe "0"

        shouldThrow<java.sql.SQLException> {
            sql { c -> c.createStatement().use { it.execute("update app_user set role = 'BOSS' where username = 'matt'") } }
        }
    }
}
