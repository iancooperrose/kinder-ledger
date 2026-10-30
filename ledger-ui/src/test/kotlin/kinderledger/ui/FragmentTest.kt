package kinderledger.ui

import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.get

/** `HX-Request` gets the fragment only; everything else (including a history restore) the full page (plan §6). */
class FragmentTest : UiTest() {

    private fun ledger(vararg headers: Pair<String, String>) = mvc.get("/ledger?type=spending") {
        with(signedIn(TestUser.IAN))
        headers.forEach { (k, v) -> header(k, v) }
    }.andExpect { status { isOk() } }.andReturn().response.contentAsString

    @Test
    fun `HTMX requests get the fragment only`() {
        val html = ledger("HX-Request" to "true")
        html.trim() shouldStartWith """<section id="ledger-table">"""
        html shouldNotContain "<html"
        html shouldNotContain "<nav>"
    }

    @Test
    fun `plain requests get the full page with the fragment inside`() {
        val html = ledger()
        html shouldContain "<html"
        html shouldContain """<section id="ledger-table">"""
        html shouldContain """hx-get="/ledger""""
    }

    @Test
    fun `a history restore gets the full page`() {
        ledger("HX-Request" to "true", "HX-History-Restore-Request" to "true") shouldContain "<html"
    }

    @Test
    fun `API errors on HTMX requests are retargeted to the message area`() {
        stub(
            com.github.tomakehurst.wiremock.client.WireMock.get(com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo("/api/v1/transactions")).atPriority(1),
            "problem-validation", 400,
        )
        mvc.get("/ledger") { with(signedIn(TestUser.IAN)); header("HX-Request", "true") }.andExpect {
            status { isUnprocessableContent() }
            header { string("HX-Retarget", "#flash") }
            content { string(org.hamcrest.Matchers.containsString("""<article class="problem" role="alert">""")) }
        }
    }

    @Test
    fun `pages carry the CSRF token in their forms and load HTMX and Pico locally`() {
        val html = ledger()
        html shouldContain """name="_csrf""""
        html shouldContain """src="/webjars/htmx.org/2.0.11/dist/htmx.min.js""""
        html shouldContain """href="/webjars/picocss__pico/2.1.1/css/pico.min.css""""
        html shouldNotContain "https://"
    }
}
