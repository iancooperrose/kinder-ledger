package kinderledger.ui

import com.github.tomakehurst.wiremock.client.WireMock.equalTo
import com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post

/** Every page in plan §6 renders for each role; admin-only pages and controls are only there for the admin. */
class PagesTest : UiTest() {

    private fun page(user: TestUser, path: String): String =
        mvc.get(path) { with(signedIn(user)) }.andExpect { status { isOk() } }.andReturn().response.contentAsString

    /** Denied requests are forwarded to `/forbidden` (MockMvc records the forward without following it). */
    private fun forbidden(user: TestUser, path: String) {
        mvc.get(path) { with(signedIn(user)) }.andExpect { status { isForbidden() }; forwardedUrl("/forbidden") }
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("sharedPages")
    fun `shared pages render for every role`(user: TestUser, path: String, marker: String) {
        val html = page(user, path)
        html shouldContain "<html"
        html shouldContain marker
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("adminPages")
    fun `admin pages render for the admin and are forbidden to everyone else`(path: String, marker: String) {
        page(TestUser.IAN, path) shouldContain marker
        forbidden(TestUser.MICAH, path)
        forbidden(TestUser.AIMEE, path)
        forbidden(TestUser.CONNOR, path)
        api.verify(0, getRequestedFor(urlPathEqualTo("/api/v1/export.csv")))
    }

    @Test
    fun `the forbidden page says so, for denied posts too`() {
        mvc.get("/forbidden") { with(signedIn(TestUser.AIMEE)) }
            .andExpect { status { isForbidden() } }.andReturn().response.contentAsString shouldContain "Not allowed"
        // A denied POST is forwarded as a POST.
        mvc.post("/forbidden") { with(signedIn(TestUser.AIMEE)); with(csrf()) }
            .andExpect { status { isForbidden() } }.andReturn().response.contentAsString shouldContain "Not allowed"
    }

    @Test
    fun `the token from the session goes to the API`() {
        page(TestUser.AIMEE, "/")
        api.verify(getRequestedFor(urlPathEqualTo("/api/v1/balances")).withHeader("Authorization", equalTo("Bearer token-aimee")))
    }

    @Test
    fun `dashboard shows balances, negatives in red, the next allowance and the withholding badge`() {
        val html = page(TestUser.IAN, "/")
        html shouldContain "$6,992.64"
        html shouldContain """<td class="num negative">−$3.58</td>"""
        html shouldContain "Next allowance Sun 1 Nov 2026"
        html shouldContain "half – withheld"
    }

    @Test
    fun `READ_OWN sees only their own child`() {
        val html = page(TestUser.CONNOR, "/")
        html shouldContain "Connor Bouchard"
        html shouldNotContain "Kathleen"
        html shouldNotContain "Elizabeth"
        // One child: no child filter on the ledger.
        page(TestUser.CONNOR, "/ledger") shouldNotContain """name="owner""""
    }

    @Test
    fun `ledger strikes through void rows and highlights negative balances`() {
        val html = page(TestUser.AIMEE, "/ledger")
        html shouldContain """<tr class="void" data-id="019a2b3c-0000-7000-8000-000000000002">"""
        html shouldContain """<td class="num negative">−$20.54</td>"""
        html shouldContain "Page 1 of 3"
        html shouldContain "/ledger?includeVoid=true&amp;page=1"
    }

    @Test
    fun `ledger filters are passed to the API`() {
        page(TestUser.IAN, "/ledger?owner=kathleen-bouchard&type=savings&from=2026-01-01&kind=&q=gift&page=2")
        api.verify(
            getRequestedFor(urlPathEqualTo("/api/v1/transactions"))
                .withQueryParam("owner", equalTo("kathleen-bouchard"))
                .withQueryParam("type", equalTo("savings"))
                .withQueryParam("from", equalTo("2026-01-01"))
                .withQueryParam("q", equalTo("gift"))
                .withQueryParam("page", equalTo("2"))
                .withQueryParam("includeVoid", equalTo("true")),
        )
    }

    @Test
    fun `transaction page shows the edit history`() {
        val html = page(TestUser.CONNOR, "/transactions/$TXN")
        html shouldContain "Edit history"
        html shouldContain "description: Allowance → Allowance (corrected)"
        html shouldContain "<code>8b7c6d5e</code>"
    }

    @Test
    fun `admin controls are present for the admin only`() {
        val admin = page(TestUser.IAN, "/transactions/$TXN")
        admin shouldContain "/transactions/$TXN/edit"
        admin shouldContain "/transactions/$TXN/void"
        page(TestUser.IAN, "/") shouldContain "New entry"
        page(TestUser.IAN, "/withholding") shouldContain "hx-post=\"/withholding/connor-bouchard/2026-11-01\""

        for (user in listOf(TestUser.MICAH, TestUser.AIMEE, TestUser.CONNOR)) {
            val txn = page(user, "/transactions/$TXN")
            txn shouldNotContain "/edit"
            txn shouldNotContain "/void"
            val nav = page(user, "/")
            nav shouldNotContain "New entry"
            nav shouldNotContain "/admin/"
            nav shouldNotContain "/export"
            page(user, "/withholding") shouldNotContain "hx-post"
        }
    }

    @Test
    fun `Add expense appears for contributors and the admin, not for read-only users and kids`() {
        for (user in listOf(TestUser.IAN, TestUser.MICAH)) {
            page(user, "/") shouldContain """<a href="/expenses/new">Add expense</a>"""
            page(user, "/") shouldContain "/expenses/new?owner=connor-bouchard"
            page(user, "/ledger") shouldContain "Add expense"
        }
        for (user in listOf(TestUser.AIMEE, TestUser.CONNOR)) {
            page(user, "/") shouldNotContain "Add expense"
            page(user, "/ledger") shouldNotContain "Add expense"
        }
    }

    @Test
    fun `the users page shows the role, single-use status and expiry, with the role picker only for adults`() {
        val html = page(TestUser.IAN, "/admin/users")
        html shouldContain "single-use until Wed 4 Nov 2026 09:30 UTC"
        html shouldContain "used (waiting for a new password)"
        html shouldContain "expired"
        html shouldContain "no password"
        html shouldContain "/admin/users/michelle/role"
        html shouldContain "/admin/users/aimee/role"
        html shouldNotContain "/admin/users/connor/role"
        html shouldNotContain "/admin/users/ian/role"
    }

    @Test
    fun `withholding explains children under 13`() {
        page(TestUser.AIMEE, "/withholding") shouldContain "Coop is under 13"
    }

    companion object {
        const val TXN = "019a2b3c-0000-7000-8000-000000000001"

        @JvmStatic
        fun sharedPages() = TestUser.entries.flatMap { user ->
            listOf(
                Arguments.of(user, "/", "Balances"),
                Arguments.of(user, "/ledger", "id=\"ledger-table\""),
                Arguments.of(user, "/transactions/$TXN", "Edit history"),
                Arguments.of(user, "/withholding", "Withholding"),
                Arguments.of(user, "/password", "Change password"),
            )
        }

        @JvmStatic
        fun adminPages() = listOf(
            Arguments.of("/transactions/new", "Deposit or withdrawal"),
            Arguments.of("/admin/adjust", "Audit"),
            Arguments.of("/admin/interest", "Post interest"),
            Arguments.of("/admin/settings", "Interest (market)"),
            Arguments.of("/admin/users", "single-use until"),
            Arguments.of("/admin/status", "3893 rows"),
            Arguments.of("/export", "Export CSV"),
        )
    }
}
