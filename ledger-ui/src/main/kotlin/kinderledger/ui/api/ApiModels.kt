package kinderledger.ui.api

import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.UUID

// JSON shapes of the API (`ledger-api`, plan §5). Amounts stay strings, as the API sends them.

data class UserView(val username: String, val role: String, val owner: String?, val ownerName: String?, val mustChangePassword: Boolean)
data class TokenResponse(val token: String, val expiresAt: Instant, val user: UserView)

data class Child(val id: String, val ownerName: String, val nickname: String, val dateOfBirth: LocalDate)

data class Balance(val owner: String, val ownerName: String, val type: String, val balance: String, val negative: Boolean)
data class Balances(val asOf: LocalDate, val accounts: List<Balance>)

data class Transaction(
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
    val isVoid get() = status == "void"
    val isNegative get() = balance.startsWith("-")
}

data class TransactionPage(val items: List<Transaction>, val page: Int, val size: Int, val total: Long) {
    val pages get() = if (total == 0L) 1 else ((total + size - 1) / size).toInt()
    val hasPrevious get() = page > 0
    val hasNext get() = page + 1 < pages
}

/** `before` and `after` use the CSV v2 column names. */
data class AuditEvent(
    val id: Long,
    val at: OffsetDateTime,
    val username: String,
    val action: String,
    val txnId: UUID?,
    val before: Map<String, Any?>?,
    val after: Map<String, Any?>?,
    val dataCommit: String?,
) {
    /** Fields that changed, in CSV column order; balances are derived, so they're left out. */
    val changes: List<Triple<String, String?, String?>>
        get() = listOf("date", "description", "amount", "status", "rate")
            .map { Triple(it, before?.get(it)?.toString(), after?.get(it)?.toString()) }
            .filter { (_, b, a) -> b != a }
}

data class ScheduleWeek(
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

data class Warning(val kind: String, val id: String, val owner: String, val type: String?, val date: LocalDate, val amount: String)
data class WriteResult(val transactions: List<Transaction>, val warnings: List<Warning>)

data class Override(val owner: String, val sunday: LocalDate, val mode: String, val reason: String, val createdBy: String)
data class OverrideChange(val override: Override?, val transactions: List<Transaction>, val warnings: List<Warning>)

data class Adjustment(val computedBalance: String, val verifiedBalance: String, val difference: String, val transactions: List<Transaction>, val warnings: List<Warning>)

data class Tier(val minBalance: String, val maxBalance: String?, val monthlyRate: String?, val label: String)
data class InterestSettings(val tiers: List<Tier>, val marketMonthlyRate: String?)

data class AdminUser(
    val username: String,
    val role: String,
    val owner: String?,
    val enabled: Boolean,
    val hasPassword: Boolean,
    val mustChangePassword: Boolean,
    /** `none`, `single-use`, `expired`, `used` or `set`. */
    val passwordStatus: String,
    val singleUseExpiresAt: Instant?,
) {
    /** Only the adults swap between CONTRIBUTOR and READ_ALL (D-102). */
    val roleChangeable get() = role == "CONTRIBUTOR" || role == "READ_ALL"
}

data class SystemEvent(val at: OffsetDateTime, val kind: String, val outcome: String, val message: String)
data class Commit(val id: String, val message: String, val at: Instant, val author: String)
data class LedgerStatus(val state: String, val rows: Int?, val sha256: String?, val reason: String?, val errors: List<String>)
data class SystemStatus(
    val today: LocalDate,
    val ledger: LedgerStatus,
    val dataRepo: Commit?,
    val catchUpAfter: LocalDate,
    val marketMonthlyRate: String?,
    val lastJob: SystemEvent?,
    val problems: List<SystemEvent>,
)

data class PlannedRow(val date: LocalDate, val owner: String, val type: String, val amount: String, val description: String)
data class PlannedInterest(val date: LocalDate, val owner: String, val balance: String, val rate: String, val amount: String, val description: String)
data class CatchUp(
    val today: LocalDate,
    val dryRun: Boolean,
    val count: Int,
    val rows: List<PlannedRow>,
    val interest: List<PlannedInterest>,
    val interestWarnings: List<String>,
)

/** Request bodies. */
data class CreateTransaction(
    val owner: String,
    val type: String,
    val date: LocalDate,
    val description: String,
    val amount: String,
    val kind: String,
    val acknowledgeNegativeBalance: Boolean,
)

data class CreateExpense(val owner: String, val date: LocalDate, val description: String, val amount: String, val acknowledgeNegativeBalance: Boolean)

data class EditTransaction(val date: LocalDate?, val description: String?, val amount: String?, val acknowledgeNegativeBalance: Boolean)
data class AdjustmentRequest(val owner: String, val type: String, val asOf: LocalDate, val verifiedBalance: String, val acknowledgeNegativeBalance: Boolean)

/** Filters for `GET /transactions` and `GET /export.csv`. Blank values mean "any". */
data class LedgerFilter(
    val owner: String? = null,
    val type: String? = null,
    val from: LocalDate? = null,
    val to: LocalDate? = null,
    val kind: String? = null,
    val q: String? = null,
    val includeVoid: Boolean = true,
    val page: Int = 0,
) {
    fun params(): Map<String, String> = buildMap {
        owner?.takeIf { it.isNotBlank() }?.let { put("owner", it) }
        type?.takeIf { it.isNotBlank() }?.let { put("type", it) }
        from?.let { put("from", it.toString()) }
        to?.let { put("to", it.toString()) }
        kind?.takeIf { it.isNotBlank() }?.let { put("kind", it) }
        q?.takeIf { it.isNotBlank() }?.let { put("q", it) }
        put("includeVoid", includeVoid.toString())
    }
}
