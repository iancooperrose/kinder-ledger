package kinderledger.ui.api

import kinderledger.ui.security.SessionUser
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.core.ParameterizedTypeReference
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatusCode
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.util.UriBuilder
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.time.LocalDate

@ConfigurationProperties("ledger")
data class UiProperties(val apiBaseUrl: String)

/**
 * An RFC 9457 problem from the API (plan §5). [code] is the part after `urn:kinder-ledger:`.
 * For `negative-balance`, [warnings] holds the projected balances.
 */
class ApiException(val status: Int, val code: String, val detail: String, val warnings: List<Map<String, Any?>> = emptyList()) :
    RuntimeException("API $status $code: $detail") {
    val isNegativeBalance get() = code == NEGATIVE_BALANCE

    companion object {
        const val NEGATIVE_BALANCE = "negative-balance"
    }
}

/**
 * The UI's only way to the API. Each call carries the signed-in user's token from the session
 * (plan §6); without one (login), no `Authorization` header is sent.
 */
@Component
class LedgerApiClient(properties: UiProperties, json: JsonMapper) {

    private val http = RestClient.builder()
        .baseUrl(properties.apiBaseUrl.trimEnd('/') + "/api/v1")
        .configureMessageConverters { it.registerDefaults().withJsonConverter(JacksonJsonHttpMessageConverter(json)) }
        .requestInterceptor { request, body, execution ->
            currentToken()?.let { request.headers.setBearerAuth(it) }
            execution.execute(request, body)
        }
        .defaultStatusHandler(HttpStatusCode::isError) { _, response ->
            val problem = runCatching { json.readValue(response.body, Map::class.java) }.getOrNull().orEmpty()
            @Suppress("UNCHECKED_CAST")
            throw ApiException(
                status = response.statusCode.value(),
                code = (problem["type"] as? String)?.substringAfterLast(':') ?: "error",
                detail = problem["detail"] as? String ?: response.statusText,
                warnings = problem["warnings"] as? List<Map<String, Any?>> ?: emptyList(),
            )
        }
        .build()

    private fun currentToken() = (SecurityContextHolder.getContext().authentication?.principal as? SessionUser)?.token

    // Auth

    fun login(username: String, password: String): TokenResponse =
        post("/auth/login", mapOf("username" to username, "password" to password))

    /** [current] is null for the first change after a single-use sign-in; the API then needs no current password (D-91). */
    fun changePassword(current: String?, new: String): TokenResponse =
        post("/auth/password", if (current == null) mapOf("newPassword" to new) else mapOf("currentPassword" to current, "newPassword" to new))

    // Reads (scoped by the API, D-32)

    fun children(): List<Child> = get({ it.path("/children").build() })

    fun balances(asOf: LocalDate? = null): Balances = get({ b -> b.path("/balances").also { asOf?.let { d -> it.queryParam("asOf", d) } }.build() })

    fun transactions(filter: LedgerFilter, size: Int = PAGE_SIZE): TransactionPage = get({ b ->
        b.path("/transactions")
        filter.params().forEach { (k, v) -> b.queryParam(k, v) }
        b.queryParam("page", filter.page).queryParam("size", size).build()
    })

    fun transaction(id: String): Transaction = get({ it.path("/transactions/{id}").build(id) })

    fun history(id: String): List<AuditEvent> = get({ it.path("/transactions/{id}/history").build(id) })

    fun schedule(owner: String, past: Int = 8, next: Int = 8): List<ScheduleWeek> =
        get({ it.path("/children/{owner}/schedule").queryParam("past", past).queryParam("next", next).build(owner) })

    // Admin writes

    fun createTransaction(body: CreateTransaction): WriteResult = post("/transactions", body)

    fun editTransaction(id: String, body: EditTransaction): WriteResult =
        http.patch().uri("/transactions/{id}", id).body(body).retrieve().body(WriteResult::class.java)!!

    fun voidTransaction(id: String, acknowledgeNegativeBalance: Boolean): WriteResult =
        post("/transactions/$id/void", mapOf("acknowledgeNegativeBalance" to acknowledgeNegativeBalance))

    /** A Spending withdrawal for a child, by a contributor or the admin (D-89). */
    fun createExpense(body: CreateExpense): WriteResult = post("/expenses", body)

    fun adjust(body: AdjustmentRequest): Adjustment = post("/adjustments", body)

    fun postInterest(owner: String, month: String, replace: Boolean): WriteResult =
        post("/interest/postings", mapOf("owner" to owner, "month" to month, "replace" to replace))

    fun setOverride(owner: String, sunday: LocalDate, mode: String, reason: String): OverrideChange =
        http.put().uri("/children/{owner}/overrides/{sunday}", owner, sunday).body(mapOf("mode" to mode, "reason" to reason))
            .retrieve().body(OverrideChange::class.java)!!

    fun clearOverride(owner: String, sunday: LocalDate): OverrideChange =
        http.delete().uri("/children/{owner}/overrides/{sunday}", owner, sunday).retrieve().body(OverrideChange::class.java)!!

    fun interestSettings(): InterestSettings = get({ it.path("/settings/interest").build() })

    fun setMarketRate(rate: String?): InterestSettings =
        http.put().uri("/settings/interest").body(mapOf("marketMonthlyRate" to rate)).retrieve().body(InterestSettings::class.java)!!

    fun users(): List<AdminUser> = get({ it.path("/users").build() })

    fun setTemporaryPassword(username: String, password: String) {
        http.post().uri("/users/{u}/password", username).body(mapOf("temporaryPassword" to password)).retrieve().toBodilessEntity()
    }

    fun setEnabled(username: String, enabled: Boolean): AdminUser =
        http.patch().uri("/users/{u}", username).body(mapOf("enabled" to enabled)).retrieve().body(AdminUser::class.java)!!

    fun setRole(username: String, role: String): AdminUser =
        http.patch().uri("/users/{u}", username).body(mapOf("role" to role)).retrieve().body(AdminUser::class.java)!!

    fun status(): SystemStatus = get({ it.path("/system/status").build() })

    fun catchUp(dryRun: Boolean): CatchUp =
        http.post().uri { it.path("/jobs/catch-up").queryParam("dryRun", dryRun).build() }.retrieve().body(CatchUp::class.java)!!

    /** The CSV as the API sends it, with its `Content-Disposition` file name (D-72). */
    fun export(filter: LedgerFilter): ResponseEntity<ByteArray> =
        http.get().uri { b -> b.path("/export.csv").also { filter.params().forEach { (k, v) -> b.queryParam(k, v) } }.build() }
            .retrieve().toEntity(ByteArray::class.java).let { ResponseEntity.ok().headers(pass(it.headers)).body(it.body) }

    private fun pass(headers: HttpHeaders) = HttpHeaders().apply {
        headers.contentType?.let { contentType = it }
        headers.getFirst(HttpHeaders.CONTENT_DISPOSITION)?.let { set(HttpHeaders.CONTENT_DISPOSITION, it) }
    }

    private inline fun <reified T : Any> get(noinline uri: (UriBuilder) -> URI): T =
        http.get().uri(uri).retrieve().body(object : ParameterizedTypeReference<T>() {})!!

    private inline fun <reified T : Any> post(path: String, body: Any): T =
        http.post().uri(path).body(body).retrieve().body(object : ParameterizedTypeReference<T>() {})!!

    companion object {
        const val PAGE_SIZE = 50
    }
}
