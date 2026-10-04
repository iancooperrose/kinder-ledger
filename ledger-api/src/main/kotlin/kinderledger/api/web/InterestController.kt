package kinderledger.api.web

import kinderledger.api.auth.CurrentUser
import kinderledger.api.interest.InterestService
import kinderledger.api.interest.InterestSettingsService
import kinderledger.domain.Owner
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.time.YearMonth
import java.time.format.DateTimeParseException

data class TierView(val minBalance: String, val maxBalance: String?, val monthlyRate: String?, val label: String)
data class InterestSettingsView(val tiers: List<TierView>, val marketMonthlyRate: String?)
data class MarketRateRequest(val marketMonthlyRate: String?)
data class InterestPostRequest(val owner: String, val month: String, val replace: Boolean = false)
data class WriteView(val transactions: List<TransactionView>, val warnings: List<WarningView>)

/** Interest settings and manual postings (plan §4.6). Admin only (security rules). */
@RestController
@RequestMapping("/api/v1")
class InterestController(private val settings: InterestSettingsService, private val interest: InterestService) {

    @GetMapping("/settings/interest")
    fun get() = view()

    @PutMapping("/settings/interest")
    fun put(@AuthenticationPrincipal jwt: Jwt, @RequestBody body: MarketRateRequest): InterestSettingsView {
        val rate = body.marketMonthlyRate?.takeIf { it.isNotBlank() }?.let {
            it.toBigDecimalOrNull() ?: throw BadRequestException("marketMonthlyRate must be a decimal such as 0.0030")
        }
        settings.setMarketRate(CurrentUser.of(jwt).username, rate)
        return view()
    }

    @PostMapping("/interest/postings")
    fun post(@AuthenticationPrincipal jwt: Jwt, @RequestBody body: InterestPostRequest): WriteView {
        val owner = Owner.bySlug(body.owner) ?: throw NotFoundException("child ${body.owner} not found")
        val month = try {
            YearMonth.parse(body.month)
        } catch (_: DateTimeParseException) {
            throw BadRequestException("month must be YYYY-MM")
        }
        val result = interest.post(CurrentUser.of(jwt).username, owner, month, body.replace)
        return WriteView(result.rows.map(TransactionView::of), result.warnings.map(WarningView::of))
    }

    private fun view(): InterestSettingsView {
        val s = settings.current()
        return InterestSettingsView(
            s.tiers.map { TierView(it.min.toString(), it.max?.toString(), it.monthlyRate?.toPlainString(), it.label) },
            s.marketMonthlyRate?.toPlainString(),
        )
    }

}
