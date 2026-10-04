package kinderledger.api.web

import kinderledger.api.admin.TransactionService
import kinderledger.api.allowance.SettingsRepository
import kinderledger.api.auth.AuthService
import kinderledger.api.auth.CurrentUser
import kinderledger.api.auth.UserRepository
import kinderledger.api.interest.InterestSettingsService
import kinderledger.api.ledger.DataRepo
import kinderledger.api.ledger.LedgerLoadState
import kinderledger.api.ledger.LedgerLoader
import kinderledger.api.ledger.WriteResult
import kinderledger.api.ledger.byCode
import kinderledger.domain.AccountType
import kinderledger.domain.Kind
import kinderledger.domain.Money
import kinderledger.domain.Owner
import kinderledger.domain.csv.CsvLedgerCodec
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.UUID

data class CreateTransactionRequest(
    val owner: String,
    val type: String,
    val date: LocalDate,
    val description: String,
    /** Positive; the kind sets the sign. */
    val amount: String,
    val kind: String,
    val acknowledgeNegativeBalance: Boolean = false,
)

/** Omitted fields are unchanged. `amount` is signed, as stored (withdrawals negative). */
data class EditTransactionRequest(
    val date: LocalDate? = null,
    val description: String? = null,
    val amount: String? = null,
    val acknowledgeNegativeBalance: Boolean = false,
)

data class VoidRequest(val acknowledgeNegativeBalance: Boolean = false)
data class AdjustmentRequest(val owner: String, val type: String, val asOf: LocalDate, val verifiedBalance: String, val acknowledgeNegativeBalance: Boolean = false)
data class AdjustmentView(val computedBalance: String, val verifiedBalance: String, val difference: String, val transactions: List<TransactionView>, val warnings: List<WarningView>)
data class UserAdminView(val username: String, val role: String, val owner: String?, val enabled: Boolean, val hasPassword: Boolean, val mustChangePassword: Boolean)
data class UserPatchRequest(val enabled: Boolean? = null)

data class EventView(val at: OffsetDateTime, val kind: String, val outcome: String, val message: String)
data class CommitView(val id: String, val message: String, val at: Instant, val author: String)
data class LedgerStatusView(val state: String, val rows: Int?, val sha256: String?, val reason: String?, val errors: List<String>)
data class StatusView(
    val today: LocalDate,
    val ledger: LedgerStatusView,
    val dataRepo: CommitView?,
    val catchUpAfter: LocalDate,
    val marketMonthlyRate: String?,
    val lastJob: EventView?,
    val problems: List<EventView>,
)

/** Admin-only endpoints (plan §5, Phase 7). Access is enforced by the security rules. */
@RestController
@RequestMapping("/api/v1")
class AdminController(
    private val transactions: TransactionService,
    private val queries: LedgerQueries,
    private val auth: AuthService,
    private val users: UserRepository,
    private val loader: LedgerLoader,
    private val repo: DataRepo,
    private val settings: SettingsRepository,
    private val interestSettings: InterestSettingsService,
    private val clock: Clock,
) {

    @PostMapping("/transactions")
    @ResponseStatus(HttpStatus.CREATED)
    fun create(@AuthenticationPrincipal jwt: Jwt, @RequestBody body: CreateTransactionRequest): WriteView {
        val kind = Kind.byCode(body.kind) ?: throw BadRequestException("kind must be deposit or withdrawal")
        return view(transactions.create(actor(jwt), owner(body.owner), type(body.type), body.date, body.description, money(body.amount), kind, body.acknowledgeNegativeBalance))
    }

    @PatchMapping("/transactions/{id}")
    fun edit(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: UUID, @RequestBody body: EditTransactionRequest) =
        view(transactions.edit(actor(jwt), id, body.date, body.description, body.amount?.let(::money), body.acknowledgeNegativeBalance))

    @PostMapping("/transactions/{id}/void")
    fun void(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: UUID, @RequestBody(required = false) body: VoidRequest?) =
        view(transactions.void(actor(jwt), id, body?.acknowledgeNegativeBalance ?: false))

    @PostMapping("/adjustments")
    fun adjust(@AuthenticationPrincipal jwt: Jwt, @RequestBody body: AdjustmentRequest): AdjustmentView {
        val r = transactions.adjust(actor(jwt), owner(body.owner), type(body.type), body.asOf, money(body.verifiedBalance), body.acknowledgeNegativeBalance)
        return AdjustmentView(
            r.computed.toString(), r.verified.toString(), r.difference.toString(),
            r.write?.rows?.map(TransactionView::of).orEmpty(), r.write?.warnings?.map(WarningView::of).orEmpty(),
        )
    }

    /** CSV v2 (D-40), in file order. Unfiltered with void rows it's byte-identical to the source of truth. */
    @GetMapping("/export.csv")
    fun export(
        @RequestParam(required = false) owner: String?,
        @RequestParam(required = false) type: String?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
        @RequestParam(required = false) kind: String?,
        @RequestParam(defaultValue = "true") includeVoid: Boolean,
    ): ResponseEntity<String> {
        val filter = TransactionFilter(
            owner = owner?.let(::owner),
            type = type?.let(::type),
            from = from,
            to = to,
            kind = kind?.let { Kind.byCode(it) ?: throw BadRequestException("unknown kind '$it'") },
            includeVoid = includeVoid,
        )
        val name = listOfNotNull("kinder-ledger", owner, type, from?.toString(), to?.toString()).joinToString("-") + ".csv"
        return ResponseEntity.ok()
            .contentType(MediaType("text", "csv", Charsets.UTF_8))
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"$name\"")
            .body(CsvLedgerCodec.write(queries.export(filter)))
    }

    @GetMapping("/users")
    fun users() = users.findAll().map { UserAdminView(it.username, it.role.name, it.owner?.slug, it.enabled, it.passwordHash != null, it.mustChangePassword) }

    @PatchMapping("/users/{username}")
    fun patchUser(@AuthenticationPrincipal jwt: Jwt, @PathVariable username: String, @RequestBody body: UserPatchRequest): UserAdminView {
        val enabled = body.enabled ?: throw BadRequestException("nothing to change: send {\"enabled\": true|false}")
        val u = auth.setEnabled(actor(jwt), username, enabled)
        return UserAdminView(u.username, u.role.name, u.owner?.slug, u.enabled, u.passwordHash != null, u.mustChangePassword)
    }

    @GetMapping("/system/status")
    fun status(): StatusView {
        val ledger = when (val s = loader.state) {
            is LedgerLoadState.Loaded -> LedgerStatusView("loaded", s.rows, s.sha256, null, emptyList())
            is LedgerLoadState.Failed -> LedgerStatusView("failed", null, null, s.reason, s.errors)
            LedgerLoadState.NotLoaded -> LedgerStatusView("not-loaded", null, null, null, emptyList())
        }
        val events = queries.recentEvents(200, problemsOnly = false)
        return StatusView(
            today = LocalDate.now(clock),
            ledger = ledger,
            dataRepo = runCatching { repo.lastCommit() }.getOrNull()?.let { CommitView(it.id, it.message, it.at, it.author) },
            catchUpAfter = settings.catchUpAfter(),
            marketMonthlyRate = interestSettings.current().marketMonthlyRate?.toPlainString(),
            lastJob = events.firstOrNull { it.kind == "job" }?.let { EventView(it.at, it.kind, it.outcome, it.message) },
            problems = queries.recentEvents(20, problemsOnly = true).map { EventView(it.at, it.kind, it.outcome, it.message) },
        )
    }

    private fun actor(jwt: Jwt) = CurrentUser.of(jwt).username
    private fun owner(slug: String) = Owner.bySlug(slug) ?: throw BadRequestException("unknown owner '$slug'")
    private fun type(code: String) = AccountType.byCode(code) ?: throw BadRequestException("type must be spending or savings")
    private fun money(text: String) = Money.parseCsv(text.trim()) ?: throw BadRequestException("amount '$text' must have exactly 2 decimals, e.g. 12.50")
    private fun view(r: WriteResult) = WriteView(r.rows.map(TransactionView::of), r.warnings.map(WarningView::of))
}
