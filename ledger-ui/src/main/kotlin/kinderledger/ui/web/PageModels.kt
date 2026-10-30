package kinderledger.ui.web

import kinderledger.ui.api.AuditEvent
import kinderledger.ui.api.Balance
import kinderledger.ui.api.Child
import kinderledger.ui.api.LedgerFilter
import kinderledger.ui.api.ScheduleWeek
import kinderledger.ui.api.Transaction
import kinderledger.ui.api.TransactionPage
import kinderledger.ui.api.Warning
import java.time.LocalDate

data class ChildCard(val child: Child, val spending: Balance?, val savings: Balance?, val next: ScheduleWeek?) {
    /** Half or none on the next Sunday (the withholding badge, plan §6). */
    val withheld get() = next != null && next.mode != "full"
}

data class Dashboard(val asOf: LocalDate, val cards: List<ChildCard>)

data class LedgerPage(val children: List<Child>, val filter: LedgerFilter, val result: TransactionPage) {
    /** Query string for a page link, keeping the filters. */
    fun pageQuery(page: Int) = (filter.params() + ("page" to page.toString()))
        .entries.joinToString("&") { (k, v) -> "$k=" + java.net.URLEncoder.encode(v, Charsets.UTF_8) }
}

data class TransactionDetail(val txn: Transaction, val history: List<AuditEvent>)

/**
 * A form that posts to the API: the values entered (re-shown on error), and what came back.
 * [confirm] is set when the API answered 422 `negative-balance`; it holds the projected balances.
 */
data class FormState(
    val values: Map<String, String> = emptyMap(),
    val error: String? = null,
    val confirm: List<Map<String, Any?>>? = null,
    val done: String? = null,
    val transactions: List<Transaction> = emptyList(),
    val warnings: List<Warning> = emptyList(),
) {
    operator fun get(name: String) = values[name].orEmpty()
    fun selected(name: String, value: String) = values[name] == value
}

data class WithholdingChild(val child: Child, val weeks: List<ScheduleWeek>, val form: FormState = FormState()) {
    val eligible get() = weeks.any { it.age >= 13 }
    val anchor get() = "withholding-${child.id}"
}
