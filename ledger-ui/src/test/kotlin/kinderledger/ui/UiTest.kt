package kinderledger.ui

import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.MappingBuilder
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.equalTo
import com.github.tomakehurst.wiremock.client.WireMock.get
import com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo
import com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching
import com.github.tomakehurst.wiremock.core.WireMockConfiguration.options
import kinderledger.ui.security.SessionUser
import org.junit.jupiter.api.BeforeEach
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.RequestPostProcessor
import java.time.Instant

/** API stub bodies in `src/test/resources/stubs`, checked against the API's OpenAPI snapshot by [StubContractTest]. */
object Stubs {
    fun body(name: String): String =
        Stubs::class.java.getResource("/stubs/$name.json")?.readText() ?: error("no stub $name")

    fun json(name: String, status: Int = 200) = aResponse().withStatus(status)
        .withHeader("Content-Type", if (status >= 400) "application/problem+json" else "application/json")
        .withBody(body(name))
}

/** The kinds of user (plan §4.7), signed in the way [kinderledger.ui.security.SecurityConfig] signs them in. */
enum class TestUser(val role: String, val owner: String?, val ownerName: String?) {
    IAN("ADMIN", null, null),
    MICAH("CONTRIBUTOR", null, null),
    AIMEE("READ_ALL", null, null),
    CONNOR("READ_OWN", "connor-bouchard", "Connor Bouchard");

    val username get() = name.lowercase()
    val token get() = "token-$username"

    fun session(mustChangePassword: Boolean = false) =
        SessionUser(username, role, owner, ownerName, mustChangePassword, token, Instant.parse("2026-10-28T20:00:00Z"))
}

/**
 * MockMvc against the real UI, with WireMock standing in for the API (plan Phase 8).
 * The standard stubs answer every read; READ_OWN tokens get the scoped answers.
 */
@SpringBootTest
@AutoConfigureMockMvc
abstract class UiTest {

    @Autowired
    lateinit var mvc: MockMvc

    @BeforeEach
    fun stubReads() {
        api.resetAll()
        stub(get(urlPathEqualTo("/api/v1/children")), "children-all")
        stub(get(urlPathEqualTo("/api/v1/balances")), "balances-all")
        stub(get(urlPathMatching("/api/v1/children/[a-z-]+/schedule")), "schedule")
        stub(get(urlPathEqualTo("/api/v1/children/elizabeth-rose/schedule")), "schedule-under-13")
        stub(get(urlPathEqualTo("/api/v1/transactions")), "transactions-page")
        stub(get(urlPathMatching("/api/v1/transactions/[0-9a-f-]+")), "transaction")
        stub(get(urlPathMatching("/api/v1/transactions/[0-9a-f-]+/history")), "history")
        stub(get(urlPathEqualTo("/api/v1/settings/interest")), "interest-settings")
        stub(get(urlPathEqualTo("/api/v1/users")), "users")
        stub(get(urlPathEqualTo("/api/v1/system/status")), "status")
        // Scoped answers for READ_OWN (D-32), matched first.
        val own = { b: MappingBuilder -> b.withHeader("Authorization", equalTo("Bearer ${TestUser.CONNOR.token}")).atPriority(1) }
        stub(own(get(urlPathEqualTo("/api/v1/children"))), "children-connor")
        stub(own(get(urlPathEqualTo("/api/v1/balances"))), "balances-connor")
    }

    fun stub(mapping: MappingBuilder, body: String, status: Int = 200) {
        api.stubFor(mapping.atPriority(mapping.build().priority ?: 5).willReturn(Stubs.json(body, status)))
    }

    fun signedIn(user: TestUser, mustChangePassword: Boolean = false): RequestPostProcessor =
        authentication(user.session(mustChangePassword).toAuthentication())

    companion object {
        val api = WireMockServer(options().dynamicPort()).apply { start() }

        @JvmStatic
        @DynamicPropertySource
        fun apiUrl(registry: DynamicPropertyRegistry) {
            registry.add("ledger.api-base-url") { api.baseUrl() }
        }
    }
}
