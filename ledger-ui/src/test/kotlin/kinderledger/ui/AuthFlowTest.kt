package kinderledger.ui

import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.equalTo
import com.github.tomakehurst.wiremock.client.WireMock.equalToJson
import com.github.tomakehurst.wiremock.client.WireMock.get
import com.github.tomakehurst.wiremock.client.WireMock.post
import com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo
import com.github.tomakehurst.wiremock.http.Fault
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kinderledger.ui.security.SessionUser
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.core.context.SecurityContext
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf
import org.springframework.security.web.context.HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post

/** Sign-in through the API, the forced password change, and what happens when the API stops accepting the token. */
class AuthFlowTest : UiTest() {

    private fun MockHttpSession.user() = (getAttribute(SPRING_SECURITY_CONTEXT_KEY) as? SecurityContext)?.authentication?.principal as? SessionUser

    private fun login(username: String, password: String, session: MockHttpSession = MockHttpSession()) = session.also {
        mvc.post("/login") {
            this.session = it
            with(csrf())
            param("username", username)
            param("password", password)
        }
    }

    @Test
    fun `anonymous users are sent to the login page`() {
        mvc.get("/ledger").andExpect { status { is3xxRedirection() }; redirectedUrl("/login") }
        mvc.get("/login").andExpect { status { isOk() }; content { string(org.hamcrest.Matchers.containsString("Sign in")) } }
    }

    @Test
    fun `HTMX requests without a session get HX-Redirect to the login page`() {
        mvc.get("/ledger") { header("HX-Request", "true") }
            .andExpect { status { isUnauthorized() }; header { string("HX-Redirect", "/login") } }
    }

    @Test
    fun `sign-in is checked by the API and the token stays in the server-side session`() {
        stub(post(urlPathEqualTo("/api/v1/auth/login")).withRequestBody(equalToJson("""{"username":"ian","password":"secret-pass"}""")), "login-ian")
        val session = login("ian", "secret-pass")
        session.user().shouldNotBeNull().token shouldBe "token-ian"
        mvc.get("/") { this.session = session }.andExpect { status { isOk() } }
    }

    @Test
    fun `a wrong password goes back to the login page with a message`() {
        stub(post(urlPathEqualTo("/api/v1/auth/login")), "problem-unauthorized", 401)
        mvc.post("/login") {
            with(csrf())
            param("username", "ian")
            param("password", "wrong-pass")
        }.andExpect { redirectedUrl("/login?error") }
        mvc.get("/login?error").andReturn().response.contentAsString shouldContain "Sign-in failed"
    }

    @Test
    fun `an unreachable API is reported as unavailable, not as a wrong password`() {
        api.stubFor(post(urlPathEqualTo("/api/v1/auth/login")).willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)))
        mvc.post("/login") {
            with(csrf())
            param("username", "ian")
            param("password", "secret-pass")
        }.andExpect { redirectedUrl("/login?unavailable") }
    }

    @Test
    fun `login form needs a CSRF token`() {
        mvc.post("/login") { param("username", "ian"); param("password", "x") }.andExpect { status { isForbidden() } }
    }

    @Test
    fun `a forced password change redirects every page until it's done`() {
        stub(post(urlPathEqualTo("/api/v1/auth/login")), "login-connor-temporary")
        val session = login("connor", "temporary-1")
        for (path in listOf("/", "/ledger", "/withholding")) {
            mvc.get(path) { this.session = session }.andExpect { redirectedUrl("/password") }
        }
        mvc.get("/ledger") { this.session = session; header("HX-Request", "true") }.andExpect { header { string("HX-Redirect", "/password") } }
        mvc.get("/password") { this.session = session }.andExpect { status { isOk() } }

        stub(
            post(urlPathEqualTo("/api/v1/auth/password"))
                .withHeader("Authorization", equalTo("Bearer token-connor"))
                .withRequestBody(equalToJson("""{"newPassword":"my-own-pass"}""")),
            "login-connor",
        )
        mvc.post("/password") {
            this.session = session
            with(csrf())
            param("newPassword", "my-own-pass")
            param("confirmPassword", "my-own-pass")
        }.andExpect { redirectedUrl("/") }
        session.user().shouldNotBeNull().mustChangePassword shouldBe false
        mvc.get("/") { this.session = session }.andExpect { status { isOk() } }
    }

    @Test
    fun `the forced change page has no current-password field, a normal one does`() {
        mvc.get("/password") { with(signedIn(TestUser.CONNOR, mustChangePassword = true)) }
            .andReturn().response.contentAsString.let {
                it shouldContain "Your single-use password has been used."
                it shouldNotContain "currentPassword"
            }
        mvc.get("/password") { with(signedIn(TestUser.CONNOR)) }.andReturn().response.contentAsString shouldContain "currentPassword"
    }

    @Test
    fun `a normal change still asks for the current password`() {
        stub(
            post(urlPathEqualTo("/api/v1/auth/password"))
                .withRequestBody(equalToJson("""{"currentPassword":"old-pass-1","newPassword":"my-own-pass"}""")),
            "login-connor",
        )
        mvc.post("/password") {
            with(signedIn(TestUser.CONNOR))
            with(csrf())
            param("currentPassword", "old-pass-1")
            param("newPassword", "my-own-pass")
            param("confirmPassword", "my-own-pass")
        }.andExpect { redirectedUrl("/") }
    }

    @Test
    fun `password change problems are shown on the form`() {
        mvc.post("/password") {
            with(signedIn(TestUser.CONNOR, mustChangePassword = true))
            with(csrf())
            param("currentPassword", "temporary-1")
            param("newPassword", "my-own-pass")
            param("confirmPassword", "my-own-typo")
        }.andExpect { status { isUnprocessableContent() } }.andReturn().response.contentAsString shouldContain "don't match"
        api.verify(0, postRequestedFor(urlPathEqualTo("/api/v1/auth/password")))
    }

    @Test
    fun `an API 401 signs the user out and sends them to the login page`() {
        stub(post(urlPathEqualTo("/api/v1/auth/login")), "login-ian")
        val session = login("ian", "secret-pass")
        stub(get(urlPathEqualTo("/api/v1/balances")).atPriority(1), "problem-unauthorized", 401)

        mvc.get("/") { this.session = session }.andExpect { redirectedUrl("/login?expired") }
        session.isInvalid shouldBe true
    }

    @Test
    fun `an API 401 on an HTMX request redirects with HX-Redirect`() {
        stub(get(urlPathEqualTo("/api/v1/transactions")).atPriority(1), "problem-unauthorized", 401)
        mvc.get("/ledger") { with(signedIn(TestUser.IAN)); header("HX-Request", "true") }
            .andExpect { header { string("HX-Redirect", "/login?expired") } }
    }

    @Test
    fun `another child's transaction is simply not found`() {
        stub(get(urlPathEqualTo("/api/v1/transactions/019a2b3c-0000-7000-8000-00000000beef")).atPriority(1), "problem-not-found", 404)
        mvc.get("/transactions/019a2b3c-0000-7000-8000-00000000beef") { with(signedIn(TestUser.CONNOR)) }
            .andExpect { status { isNotFound() } }.andReturn().response.contentAsString shouldContain "Not found"
        mvc.get("/transactions/not-a-uuid") { with(signedIn(TestUser.CONNOR)) }.andExpect { status { isNotFound() } }
    }

    @Test
    fun `sign out ends the session`() {
        stub(post(urlPathEqualTo("/api/v1/auth/login")), "login-ian")
        val session = login("ian", "secret-pass")
        mvc.post("/logout") { this.session = session; with(csrf()) }.andExpect { redirectedUrl("/login?logout") }
        session.isInvalid shouldBe true
    }
}
