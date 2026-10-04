package kinderledger.api.web

import kinderledger.api.allowance.AllowanceService
import kinderledger.api.allowance.OverrideChange
import kinderledger.api.auth.CurrentUser
import kinderledger.api.ledger.LedgerWarning
import kinderledger.api.ledger.code
import kinderledger.domain.AllowanceMode
import kinderledger.domain.Owner
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.LocalDate

data class OverrideRequest(val mode: String, val reason: String)

data class OverrideView(val owner: String, val sunday: LocalDate, val mode: String, val reason: String, val createdBy: String)
data class OverrideChangeView(val override: OverrideView?, val transactions: List<TransactionView>, val warnings: List<WarningView>)
data class WarningView(val kind: String, val id: String, val owner: String, val type: String?, val date: LocalDate, val amount: String) {
    companion object {
        fun of(w: LedgerWarning) = when (w) {
            is LedgerWarning.NegativeBalance -> WarningView("negative-balance", w.id.toString(), w.owner.slug, w.type.code, w.date, w.balance.toString())
            is LedgerWarning.InterestNotRecomputed -> WarningView("interest-not-recomputed", w.id.toString(), w.owner.slug, "savings", w.date, w.amount.toString())
        }
    }
}

data class ScheduleView(
    val sunday: LocalDate,
    val age: Int,
    val payable: Boolean,
    val mode: String,
    val reason: String?,
    val canWithhold: Boolean,
    val posted: Boolean,
    val spending: String?,
    val savings: String?,
)

data class PlannedRowView(val date: LocalDate, val owner: String, val type: String, val amount: String, val description: String)
data class CatchUpView(
    val today: LocalDate,
    val dryRun: Boolean,
    val count: Int,
    val rows: List<PlannedRowView>,
    val interest: List<PlannedInterestView>,
    val interestWarnings: List<String>,
)
data class PlannedInterestView(val date: LocalDate, val owner: String, val balance: String, val rate: String, val amount: String, val description: String)

@RestController
@RequestMapping("/api/v1")
class AllowanceController(private val allowance: AllowanceService) {

    @GetMapping("/children/{owner}/schedule")
    fun schedule(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable owner: String,
        @RequestParam(defaultValue = "8") past: Int,
        @RequestParam(defaultValue = "8") next: Int,
    ): List<ScheduleView> {
        if (past !in 1..52 || next !in 0..52) throw BadRequestException("past must be 1–52 and next 0–52")
        return allowance.schedule(childInScope(jwt, owner), past, next).map {
            ScheduleView(it.sunday, it.age, it.payable, it.mode.code, it.reason, it.canWithhold, it.posted, it.spending?.toString(), it.savings?.toString())
        }
    }

    @PutMapping("/children/{owner}/overrides/{sunday}")
    fun setOverride(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable owner: String,
        @PathVariable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) sunday: LocalDate,
        @RequestBody body: OverrideRequest,
    ): OverrideChangeView {
        val mode = AllowanceMode.byCode(body.mode)?.takeIf { it != AllowanceMode.FULL }
            ?: throw BadRequestException("mode must be half or none (clear the override for full)")
        return view(allowance.setOverride(CurrentUser.of(jwt).username, child(owner), sunday, mode, body.reason))
    }

    @DeleteMapping("/children/{owner}/overrides/{sunday}")
    fun clearOverride(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable owner: String,
        @PathVariable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) sunday: LocalDate,
    ) = view(allowance.clearOverride(CurrentUser.of(jwt).username, child(owner), sunday))

    @PostMapping("/jobs/catch-up")
    fun catchUp(@RequestParam(defaultValue = "false") dryRun: Boolean): CatchUpView {
        val result = allowance.catchUp(dryRun = dryRun)
        return CatchUpView(
            result.today, result.dryRun, result.rows.size,
            result.rows.map { PlannedRowView(it.sunday, it.owner.slug, it.type.code, it.amount.toString(), it.description) },
            result.interest.map { PlannedInterestView(it.sunday, it.owner.slug, it.balance.toString(), it.rate.toPlainString(), it.amount.toString(), it.label) },
            result.interestWarnings.map { "${it.owner.slug}: ${it.reason.code} (savings ${it.balance})" },
        )
    }

    private fun child(slug: String) = Owner.bySlug(slug) ?: throw NotFoundException("child $slug not found")

    private fun childInScope(jwt: Jwt, slug: String) =
        child(slug).takeIf { CurrentUser.of(jwt).scope.allows(it) } ?: throw NotFoundException("child $slug not found")

    private fun view(c: OverrideChange) = OverrideChangeView(
        c.override?.let { OverrideView(it.owner.slug, it.sunday, it.mode.code, it.reason, it.createdBy) },
        c.changed.map(TransactionView::of),
        c.warnings.map(WarningView::of),
    )
}
