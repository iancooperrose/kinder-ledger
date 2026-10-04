package kinderledger.api.interest

import kinderledger.api.allowance.SettingsRepository
import kinderledger.api.ledger.AuditService
import kinderledger.api.ledger.LedgerLock
import kinderledger.api.ledger.LedgerOperation
import kinderledger.api.ledger.LedgerRepository
import kinderledger.api.ledger.LedgerWriter
import kinderledger.api.ledger.NewEntry
import kinderledger.api.ledger.WriteRequest
import kinderledger.api.ledger.WriteResult
import kinderledger.domain.AccountType
import kinderledger.domain.Interest
import kinderledger.domain.InterestOutcome
import kinderledger.domain.InterestTier
import kinderledger.domain.Kind
import kinderledger.domain.Money
import kinderledger.domain.Owner
import kinderledger.domain.PlannedInterest
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import java.time.Clock
import java.time.LocalDate
import java.time.YearMonth

/** A rule that stops a manual interest post (422, plan §5). */
class InterestNotAllowedException(val code: String, message: String) : RuntimeException(message)

data class InterestSettings(val tiers: List<InterestTier>, val marketMonthlyRate: BigDecimal?)

/** Tiers (`interest_tier`, read-only in M1) and the manual market rate (`setting`, D-23). */
@Service
class InterestSettingsService(
    private val jdbc: JdbcClient,
    private val audit: AuditService,
    private val tx: TransactionTemplate,
) {
    fun current(): InterestSettings {
        val tiers = jdbc.sql("select * from interest_tier order by min_balance").query { rs, _ ->
            InterestTier(Money.of(rs.getBigDecimal("min_balance")), rs.getBigDecimal("max_balance")?.let(Money::of), rs.getBigDecimal("monthly_rate"), rs.getString("label"))
        }.list()
        val market = jdbc.sql("select value from setting where key = 'market_monthly_rate'").query { rs, _ -> rs.getString(1) }.optional().orElse(null)
        return InterestSettings(tiers, market?.let(::BigDecimal))
    }

    /** Monthly rate as a decimal with at most 4 places, 0 to 0.1 (10% a month); null clears it. */
    fun setMarketRate(actor: String, rate: BigDecimal?) {
        if (rate != null && (rate.signum() < 0 || rate > MAX_RATE || rate.stripTrailingZeros().scale() > 4)) {
            throw IllegalArgumentException("market monthly rate must be between 0.0000 and 0.1000 with at most 4 decimal places, e.g. 0.0030")
        }
        val value = rate?.setScale(4)?.toPlainString()
        val before = current().marketMonthlyRate?.toPlainString()
        tx.executeWithoutResult {
            jdbc.sql("update setting set value = ?, updated_by = ?, updated_at = now() where key = 'market_monthly_rate'").params(listOf(value, actor)).update()
            audit.recordRaw(actor, "setting_market_rate", null, null, """{"marketMonthlyRate":${before?.let { "\"$it\"" } ?: "null"}}""", """{"marketMonthlyRate":${value?.let { "\"$it\"" } ?: "null"}}""")
        }
    }

    companion object {
        private val MAX_RATE = BigDecimal("0.1000")
    }
}

/** Interest postings (plan §4.5, §4.6). The catch-up step is called from the allowance catch-up. */
@Service
class InterestService(
    private val lock: LedgerLock,
    private val writer: LedgerWriter,
    private val ledger: LedgerRepository,
    private val settings: InterestSettingsService,
    private val catchUpSettings: SettingsRepository,
    private val clock: Clock,
) {
    /**
     * Admin re-post for one child and month, dated on the month's last Sunday. Refused if interest exists
     * for that month unless [replace], which voids the old row(s) and posts a new one at today's settings.
     */
    fun post(actor: String, owner: Owner, month: YearMonth, replace: Boolean): WriteResult = lock.withLock {
        val sunday = Interest.lastSundayOf(month)
        val after = catchUpSettings.catchUpAfter()
        if (!sunday.isAfter(after)) throw InterestNotAllowedException("interest-before-app", "$month is in the imported history (up to $after)")
        if (sunday.isAfter(LocalDate.now(clock))) throw InterestNotAllowedException("interest-not-due", "$month's interest is due on $sunday")
        val rows = ledger.findAll()
        val existing = rows.filter { it.owner == owner && it.type == AccountType.SAVINGS && it.kind == Kind.INTEREST && it.isPosted && YearMonth.from(it.date) == month }
        if (existing.isNotEmpty() && !replace) {
            throw InterestNotAllowedException("interest-exists", "${owner.nickname} already has interest for $month; resend with replace=true")
        }
        val s = settings.current()
        val remaining = rows.filterNot { it in existing }
        val outcome = Interest.calculate(owner, sunday, Interest.balanceBefore(owner, sunday, remaining), s.tiers, s.marketMonthlyRate)
        if (outcome !is InterestOutcome.Post) {
            val skip = outcome as InterestOutcome.Skip
            throw InterestNotAllowedException("interest-${skip.reason.code}", "no interest for ${owner.nickname} in $month: ${skip.reason.code} (balance ${skip.balance})")
        }
        val operations = existing.map { LedgerOperation.Void(it.id) } + LedgerOperation.Insert(outcome.interest.toEntry())
        writer.write(WriteRequest(actor, operations, acknowledgeNegativeBalance = true))
    }
}

fun PlannedInterest.toEntry() = NewEntry(sunday, label, amount, owner, AccountType.SAVINGS, Kind.INTEREST, rate)
