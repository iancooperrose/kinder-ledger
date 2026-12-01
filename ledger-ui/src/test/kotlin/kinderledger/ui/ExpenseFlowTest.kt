package kinderledger.ui

import com.github.tomakehurst.wiremock.client.WireMock.equalTo
import com.github.tomakehurst.wiremock.client.WireMock.equalToJson
import com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath
import com.github.tomakehurst.wiremock.client.WireMock.post
import com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf
import org.springframework.test.web.servlet.MockHttpServletRequestDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post

/** Add expense (D-89): a Spending withdrawal by a contributor or the admin, with the D-51 confirm flow. */
class ExpenseFlowTest : UiTest() {

    private fun MockHttpServletRequestDsl.contributor(vararg params: Pair<String, String>) {
        with(signedIn(TestUser.MICAH))
        with(csrf())
        header("HX-Request", "true")
        params.forEach { (k, v) -> param(k, v) }
    }

    private val expense = arrayOf("owner" to "connor-bouchard", "date" to "2026-10-28", "description" to "Expense (art supplies)", "amount" to "12.34")

    @Test
    fun `the expense posts to the API and the form is cleared`() {
        stub(post(urlPathEqualTo("/api/v1/expenses")), "write-result-expense")
        val html = mvc.post("/expenses") { contributor(*expense) }.andExpect { status { isOk() } }.andReturn().response.contentAsString
        html shouldContain "Expense posted."
        html shouldNotContain "<html"
        html shouldNotContain """value="Expense (art supplies)""""
        api.verify(
            postRequestedFor(urlPathEqualTo("/api/v1/expenses")).withRequestBody(
                equalToJson("""{"owner":"connor-bouchard","date":"2026-10-28","description":"Expense (art supplies)","amount":"12.34","acknowledgeNegativeBalance":false}"""),
            ),
        )
    }

    @Test
    fun `below 0 shows the confirm panel, then resends with the acknowledgement`() {
        stub(post(urlPathEqualTo("/api/v1/expenses")).withRequestBody(matchingJsonPath("$.acknowledgeNegativeBalance", equalTo("false"))), "problem-negative-balance", 422)
        stub(post(urlPathEqualTo("/api/v1/expenses")).withRequestBody(matchingJsonPath("$.acknowledgeNegativeBalance", equalTo("true"))), "write-result-expense")

        val panel = mvc.post("/expenses") { contributor(*expense) }.andExpect { status { isUnprocessableContent() } }.andReturn().response.contentAsString
        panel shouldContain "This takes a balance below $0"
        panel shouldContain """hx-post="/expenses""""
        panel shouldContain """<input type="hidden" name="amount" value="12.34">"""

        mvc.post("/expenses") { contributor(*expense, "acknowledgeNegativeBalance" to "true") }
            .andExpect { status { isOk() } }.andReturn().response.contentAsString shouldContain "Expense posted."
    }

    @Test
    fun `read-only users and kids get 403, the admin is allowed`() {
        for (user in listOf(TestUser.AIMEE, TestUser.CONNOR)) {
            mvc.post("/expenses") { with(signedIn(user)); with(csrf()); expense.forEach { (k, v) -> param(k, v) } }.andExpect { status { isForbidden() } }
            mvc.get("/expenses/new") { with(signedIn(user)) }.andExpect { status { isForbidden() } }
        }
        api.verify(0, postRequestedFor(urlPathEqualTo("/api/v1/expenses")))
        mvc.get("/expenses/new") { with(signedIn(TestUser.IAN)) }.andExpect { status { isOk() } }
    }

    @Test
    fun `the child is preselected from the link, and the date is the API's today`() {
        val html = mvc.get("/expenses/new?owner=connor-bouchard") { with(signedIn(TestUser.MICAH)) }
            .andExpect { status { isOk() } }.andReturn().response.contentAsString
        html shouldContain "Add expense"
        html shouldContain "Spending withdrawal for a child. Only ian can change or void it."
        html shouldContain """<option value="connor-bouchard" selected"""
        html shouldContain """placeholder="Expense (store)""""
    }
}
