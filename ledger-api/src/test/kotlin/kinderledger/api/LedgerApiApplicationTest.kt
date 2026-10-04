package kinderledger.api

import io.kotest.matchers.string.shouldStartWith
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.simple.JdbcClient

@SpringBootTest(properties = ["ledger.data-dir=build/no-data-repo", "ledger.auth.jwt-secret=test-only-jwt-secret-0123456789abcdef"])
@Import(TestcontainersConfiguration::class)
class LedgerApiApplicationTest(@Autowired private val jdbc: JdbcClient) {

    @Test
    fun `context loads against postgres 18 even without a data repo`() {
        jdbc.sql("show server_version").query(String::class.java).single() shouldStartWith "18."
    }
}
