package kinderledger.api

import org.springframework.boot.web.server.context.WebServerApplicationContext
import org.springframework.context.ConfigurableApplicationContext
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

/** Plain HTTP calls against a running API, as the UI will make them. */
class ApiClient(context: ConfigurableApplicationContext) {
    private val port = (context as WebServerApplicationContext).webServer!!.port
    private val http = HttpClient.newHttpClient()
    val json: JsonMapper = JsonMapper.builder().build()

    fun call(method: String, path: String, token: String? = null, body: Any? = null): HttpResponse<String> {
        val publisher = body?.let { HttpRequest.BodyPublishers.ofString(json.writeValueAsString(it)) } ?: HttpRequest.BodyPublishers.noBody()
        val request = HttpRequest.newBuilder(URI("http://localhost:$port$path"))
            .method(method, publisher)
            .header("Content-Type", "application/json")
            .apply { token?.let { header("Authorization", "Bearer $it") } }
            .build()
        return http.send(request, HttpResponse.BodyHandlers.ofString())
    }

    fun get(path: String, token: String?) = call("GET", path, token)

    fun body(response: HttpResponse<String>): JsonNode = json.readTree(response.body())

    /** Logs in and returns the token, or fails with the response. */
    fun login(username: String, password: String): String {
        val r = call("POST", "/api/v1/auth/login", body = mapOf("username" to username, "password" to password))
        check(r.statusCode() == 200) { "login $username: ${r.statusCode()} ${r.body()}" }
        return body(r)["token"].asString()
    }

    fun changePassword(token: String, current: String, new: String): String {
        val r = call("POST", "/api/v1/auth/password", token, mapOf("currentPassword" to current, "newPassword" to new))
        check(r.statusCode() == 200) { "change password: ${r.statusCode()} ${r.body()}" }
        return body(r)["token"].asString()
    }

    /** The first change after a single-use sign-in sends no current password (D-91). */
    fun completeFirstSignIn(token: String, new: String): String {
        val r = call("POST", "/api/v1/auth/password", token, mapOf("newPassword" to new))
        check(r.statusCode() == 200) { "first sign-in: ${r.statusCode()} ${r.body()}" }
        return body(r)["token"].asString()
    }

    /**
     * The go-live flow for all 11 users (D-37, D-91): ian signs in with the initial password and chooses his own,
     * then issues single-use passwords; each user signs in once and chooses theirs. Returns username -> working token.
     */
    fun provisionAll(): Map<String, String> {
        val ian = completeFirstSignIn(login("ian", ApiHarness.ADMIN_INITIAL_PASSWORD), "ian-password-1")
        val tokens = mutableMapOf("ian" to ian)
        for (user in USERS - "ian") {
            val set = call("POST", "/api/v1/users/$user/password", ian, mapOf("temporaryPassword" to "temp-$user-1"))
            check(set.statusCode() == 204) { "set $user: ${set.statusCode()} ${set.body()}" }
            tokens[user] = completeFirstSignIn(login(user, "temp-$user-1"), "final-$user-1")
        }
        return tokens
    }

    companion object {
        val USERS = listOf("ian", "aimee", "matt", "michelle", "kristin", "laurel", "micah", "nora", "connor", "kate", "coop")
    }
}
