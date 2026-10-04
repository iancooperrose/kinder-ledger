package kinderledger.api.web

import kinderledger.api.auth.CurrentUser
import kinderledger.api.ledger.LedgerProperties
import kinderledger.api.ledger.byCode
import kinderledger.api.ledger.code
import kinderledger.domain.AccountType
import kinderledger.domain.Kind
import kinderledger.domain.LedgerRow
import kinderledger.domain.Owner
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

data class ChildView(val id: String, val ownerName: String, val nickname: String, val dateOfBirth: LocalDate) {
    companion object {
        fun of(o: Owner) = ChildView(o.slug, o.ownerName, o.nickname, o.dateOfBirth)
    }
}

data class TransactionView(
    val id: UUID,
    val date: LocalDate,
    val description: String,
    val amount: String,
    val balance: String,
    val owner: String,
    val ownerName: String,
    val type: String,
    val kind: String,
    val rate: String?,
    val status: String,
) {
    companion object {
        fun of(r: LedgerRow) = TransactionView(
            r.id, r.date, r.description, r.amount.toString(), r.balance.toString(), r.owner.slug, r.owner.ownerName,
            r.type.code, r.kind.code, r.rate?.toPlainString(), r.status.code,
        )
    }
}

data class BalanceView(val owner: String, val ownerName: String, val type: String, val balance: String, val negative: Boolean)
data class BalancesView(val asOf: LocalDate, val accounts: List<BalanceView>)

/** Read-only endpoints (plan §5), scoped to the caller (D-32). Out-of-scope resources are 404. */
@RestController
@RequestMapping("/api/v1")
class LedgerReadController(private val queries: LedgerQueries, private val clock: Clock, private val properties: LedgerProperties) {

    @GetMapping("/children")
    fun children(@AuthenticationPrincipal jwt: Jwt) = queries.children(CurrentUser.of(jwt).scope).map(ChildView::of)

    @GetMapping("/balances")
    fun balances(
        @AuthenticationPrincipal jwt: Jwt,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) asOf: LocalDate?,
    ): BalancesView {
        val date = asOf ?: LocalDate.now(clock)
        val accounts = queries.balances(CurrentUser.of(jwt).scope, date).map {
            BalanceView(it.owner.slug, it.owner.ownerName, it.type.code, it.balance.toString(), it.balance.isNegative())
        }
        return BalancesView(date, accounts)
    }

    @GetMapping("/transactions")
    fun transactions(
        @AuthenticationPrincipal jwt: Jwt,
        @RequestParam(required = false) owner: String?,
        @RequestParam(required = false) type: String?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
        @RequestParam(required = false) kind: String?,
        @RequestParam(required = false) q: String?,
        @RequestParam(defaultValue = "false") includeVoid: Boolean,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "50") size: Int,
        @RequestParam(defaultValue = "desc") sort: String,
    ): Page<TransactionView> {
        if (page < 0) throw BadRequestException("page must be 0 or more")
        if (size !in 1..MAX_PAGE_SIZE) throw BadRequestException("size must be between 1 and $MAX_PAGE_SIZE")
        if (sort !in setOf("asc", "desc")) throw BadRequestException("sort must be asc or desc")
        val filter = TransactionFilter(
            owner = owner?.let { Owner.bySlug(it) ?: throw BadRequestException("unknown owner '$it'") },
            type = type?.let { AccountType.byCode(it) ?: throw BadRequestException("type must be spending or savings") },
            from = from,
            to = to,
            kind = kind?.let { Kind.byCode(it) ?: throw BadRequestException("unknown kind '$it'") },
            q = q,
            includeVoid = includeVoid,
            page = page,
            size = size,
            descending = sort == "desc",
        )
        val result = queries.transactions(CurrentUser.of(jwt).scope, filter)
        return Page(result.items.map(TransactionView::of), result.page, result.size, result.total)
    }

    @GetMapping("/transactions/{id}")
    fun transaction(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: UUID) = TransactionView.of(inScope(jwt, id))

    @GetMapping("/transactions/{id}/history")
    fun history(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: UUID) = queries.history(inScope(jwt, id).id)

    @GetMapping("/audit-events")
    fun auditEvents(
        @AuthenticationPrincipal jwt: Jwt,
        @RequestParam(required = false) owner: String?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
        @RequestParam(required = false) action: String?,
    ): List<AuditEventRow> {
        val user = CurrentUser.of(jwt)
        val filter = AuditFilter(
            owner = owner?.let { Owner.bySlug(it) ?: throw BadRequestException("unknown owner '$it'") },
            from = from?.atStartOfDay(properties.zone)?.toOffsetDateTime(),
            to = to?.plusDays(1)?.atStartOfDay(properties.zone)?.toOffsetDateTime(),
            action = action,
        )
        return queries.auditEvents(user.scope, user.isAdmin, filter)
    }

    @GetMapping("/children/{owner}/overrides")
    fun overrides(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable owner: String,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
    ) = queries.overrides(childInScope(jwt, owner), from, to)

    private fun inScope(jwt: Jwt, id: UUID): LedgerRow =
        queries.transaction(CurrentUser.of(jwt).scope, id) ?: throw NotFoundException("transaction $id not found")

    private fun childInScope(jwt: Jwt, slug: String): Owner =
        Owner.bySlug(slug)?.takeIf { CurrentUser.of(jwt).scope.allows(it) } ?: throw NotFoundException("child $slug not found")

    companion object {
        const val MAX_PAGE_SIZE = 500
    }
}
