package kinderledger.ui

import com.github.tomakehurst.wiremock.client.WireMock.delete
import com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.equalTo
import com.github.tomakehurst.wiremock.client.WireMock.equalToJson
import com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath
import com.github.tomakehurst.wiremock.client.WireMock.patch
import com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.post
import com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.put
import com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo
import com.github.tomakehurst.wiremock.client.WireMock.get
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf
import org.springframework.test.web.servlet.MockHttpServletRequestDsl
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.get as mvcGet

/** Admin writes through the UI: the negative-balance confirm flow (D-51), validation, and fragments for HTMX. */
class WriteFlowTest : UiTest() {

    private fun MockHttpServletRequestDsl.admin(vararg params: Pair<String, String>) {
        with(signedIn(TestUser.IAN))
        with(csrf())
        header("HX-Request", "true")
        params.forEach { (k, v) -> param(k, v) }
    }

    private val withdrawal = arrayOf(
        "owner" to "connor-bouchard", "type" to "spending", "kind" to "withdrawal",
        "date" to "2026-10-28", "description" to "Bike", "amount" to "200",
    )

    @Test
    fun `a 422 negative-balance answer renders the confirm panel, and confirming posts with the acknowledgement`() {
        stub(post(urlPathEqualTo("/api/v1/transactions")).withRequestBody(matchingJsonPath("$.acknowledgeNegativeBalance", equalTo("false"))), "problem-negative-balance", 422)
        stub(post(urlPathEqualTo("/api/v1/transactions")).withRequestBody(matchingJsonPath("$.acknowledgeNegativeBalance", equalTo("true"))), "write-result-negative")

        val panel = mvc.post("/transactions") { admin(*withdrawal) }
            .andExpect { status { isUnprocessableContent() } }.andReturn().response.contentAsString
        panel shouldContain "This takes a balance below $0"
        panel shouldContain "−$5.54"
        panel shouldContain """<input type="hidden" name="acknowledgeNegativeBalance" value="true">"""
        panel shouldContain """<input type="hidden" name="amount" value="200">"""
        panel shouldNotContain "<html"

        val done = mvc.post("/transactions") { admin(*withdrawal, "acknowledgeNegativeBalance" to "true") }
            .andExpect { status { isOk() } }.andReturn().response.contentAsString
        done shouldContain "Posted."
        done shouldContain "Balance below $0"
        api.verify(
            postRequestedFor(urlPathEqualTo("/api/v1/transactions")).withRequestBody(
                equalToJson("""{"owner":"connor-bouchard","type":"spending","date":"2026-10-28","description":"Bike","amount":"200.00","kind":"withdrawal","acknowledgeNegativeBalance":true}"""),
            ),
        )
    }

    @Test
    fun `API validation problems are shown on the form with the values kept`() {
        stub(post(urlPathEqualTo("/api/v1/transactions")), "problem-validation", 400)
        val html = mvc.post("/transactions") { admin(*withdrawal) }
            .andExpect { status { isUnprocessableContent() } }.andReturn().response.contentAsString
        html shouldContain "Date can't be in the future"
        html shouldContain """value="Bike""""
    }

    @Test
    fun `amounts are checked before calling the API`() {
        val html = mvc.post("/transactions") { admin(*withdrawal.filter { it.first != "amount" }.toTypedArray(), "amount" to "12.345") }
            .andExpect { status { isUnprocessableContent() } }.andReturn().response.contentAsString
        html shouldContain "Amount must be an amount such as 12.50."
        api.verify(0, postRequestedFor(urlPathEqualTo("/api/v1/transactions")))
    }

    @Test
    fun `a successful post clears the description and amount, so it isn't posted twice by accident`() {
        stub(post(urlPathEqualTo("/api/v1/transactions")), "write-result")
        val html = mvc.post("/transactions") { admin(*withdrawal) }.andReturn().response.contentAsString
        html shouldContain "Posted."
        html shouldNotContain """value="Bike""""
    }

    @Test
    fun `edit sends the signed amount and void can be confirmed below $0`() {
        stub(patch(urlPathEqualTo("/api/v1/transactions/${PagesTest.TXN}")), "write-result")
        mvc.post("/transactions/${PagesTest.TXN}/edit") { admin("date" to "2026-10-25", "description" to "Allowance", "amount" to "-15.00") }
            .andExpect { status { isOk() } }
        api.verify(
            patchRequestedFor(urlPathEqualTo("/api/v1/transactions/${PagesTest.TXN}"))
                .withRequestBody(equalToJson("""{"date":"2026-10-25","description":"Allowance","amount":"-15.00","acknowledgeNegativeBalance":false}""")),
        )

        stub(post(urlPathEqualTo("/api/v1/transactions/${PagesTest.TXN}/void")), "problem-negative-balance", 422)
        val panel = mvc.post("/transactions/${PagesTest.TXN}/void") { admin() }.andReturn().response.contentAsString
        panel shouldContain """hx-post="/transactions/${PagesTest.TXN}/void""""
        panel shouldContain """name="acknowledgeNegativeBalance" value="true""""
    }

    @Test
    fun `withholding half sets the override and full clears it`() {
        stub(put(urlPathEqualTo("/api/v1/children/connor-bouchard/overrides/2026-11-01")), "override-change")
        stub(delete(urlPathEqualTo("/api/v1/children/connor-bouchard/overrides/2026-11-01")), "override-change")

        val html = mvc.post("/withholding/connor-bouchard/2026-11-01") { admin("mode" to "half", "reason" to "room not cleaned") }
            .andExpect { status { isOk() } }.andReturn().response.contentAsString
        html shouldContain """<section id="withholding-connor-bouchard">"""
        html shouldNotContain "<html"
        api.verify(
            putRequestedFor(urlPathEqualTo("/api/v1/children/connor-bouchard/overrides/2026-11-01"))
                .withRequestBody(equalToJson("""{"mode":"half","reason":"room not cleaned"}""")),
        )

        mvc.post("/withholding/connor-bouchard/2026-11-01") { admin("mode" to "full") }.andExpect { status { isOk() } }
        api.verify(deleteRequestedFor(urlPathEqualTo("/api/v1/children/connor-bouchard/overrides/2026-11-01")))
    }

    @Test
    fun `audit shows the difference`() {
        stub(post(urlPathEqualTo("/api/v1/adjustments")), "adjustment")
        val html = mvc.post("/admin/adjust") {
            admin("owner" to "connor-bouchard", "type" to "spending", "asOf" to "2026-10-28", "verifiedBalance" to "190")
        }.andReturn().response.contentAsString
        html shouldContain "Computed $194.46, verified $190.00, difference −$4.46."
        html shouldContain "Audit (reconciliation)"
    }

    @Test
    fun `users can be given a single-use password and disabled`() {
        api.stubFor(post(urlPathEqualTo("/api/v1/users/connor/password")).willReturn(aResponse().withStatus(204)))
        stub(patch(urlPathEqualTo("/api/v1/users/connor")), "users")
        mvc.post("/admin/users/connor/password") { admin("temporaryPassword" to "temp-pass-1") }
            .andReturn().response.contentAsString shouldContain "Single-use password set for connor. It works once, until Tue 20 Oct 2026 09:30 UTC."
        api.verify(postRequestedFor(urlPathEqualTo("/api/v1/users/connor/password")).withRequestBody(equalToJson("""{"temporaryPassword":"temp-pass-1"}""")))
    }

    @Test
    fun `the admin can change a user's role`() {
        stub(patch(urlPathEqualTo("/api/v1/users/michelle")), "user-michelle-read-all")
        mvc.post("/admin/users/michelle/role") { admin("role" to "READ_ALL") }
            .andReturn().response.contentAsString shouldContain "michelle is now READ_ALL. They need to sign in again."
        api.verify(patchRequestedFor(urlPathEqualTo("/api/v1/users/michelle")).withRequestBody(equalToJson("""{"role":"READ_ALL"}""")))
    }

    @Test
    fun `catch-up dry run lists the planned rows`() {
        stub(post(urlPathEqualTo("/api/v1/jobs/catch-up")), "catch-up")
        val html = mvc.post("/admin/catch-up") { admin("dryRun" to "true") }.andReturn().response.contentAsString
        html shouldContain "Dry run: 6 allowance rows, 1 interest rows"
        html shouldContain "Interest (0.5%) on $7,007.64"
    }

    @Test
    fun `read-only users can't post, even with a CSRF token`() {
        for (user in listOf(TestUser.AIMEE, TestUser.CONNOR)) {
            mvc.post("/transactions") { with(signedIn(user)); with(csrf()); withdrawal.forEach { (k, v) -> param(k, v) } }
                .andExpect { status { isForbidden() } }
            mvc.post("/withholding/connor-bouchard/2026-11-01") { with(signedIn(user)); with(csrf()); param("mode", "none") }
                .andExpect { status { isForbidden() } }
        }
        api.verify(0, postRequestedFor(urlPathEqualTo("/api/v1/transactions")))
    }

    @Test
    fun `writes need a CSRF token`() {
        mvc.post("/transactions") { with(signedIn(TestUser.IAN)); withdrawal.forEach { (k, v) -> param(k, v) } }
            .andExpect { status { isForbidden() } }
    }

    @Test
    fun `export passes the API's CSV and file name through`() {
        api.stubFor(
            get(urlPathEqualTo("/api/v1/export.csv")).willReturn(
                aResponse().withHeader("Content-Type", "text/csv;charset=UTF-8")
                    .withHeader("Content-Disposition", "attachment; filename=\"kinder-ledger-connor-bouchard.csv\"")
                    .withBody("id,date,description,amount,balance,owner,type,kind,rate,status\r\n"),
            ),
        )
        val response = mvc.mvcGet("/export.csv?owner=connor-bouchard&from=") { with(signedIn(TestUser.IAN)) }.andReturn().response
        response.status shouldBe 200
        response.getHeader("Content-Disposition") shouldBe "attachment; filename=\"kinder-ledger-connor-bouchard.csv\""
        response.contentAsString shouldBe "id,date,description,amount,balance,owner,type,kind,rate,status\r\n"
    }
}
