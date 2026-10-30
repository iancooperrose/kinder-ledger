package kinderledger.ui.web

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import kinderledger.ui.api.ApiException
import kinderledger.ui.api.CreateTransaction
import kinderledger.ui.api.EditTransaction
import kinderledger.ui.api.LedgerApiClient
import kinderledger.ui.api.LedgerFilter
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestParam
import java.time.LocalDate
import java.util.UUID

@Controller
class LedgerController(private val api: LedgerApiClient) {

    @GetMapping("/")
    fun dashboard(model: Model): String {
        val balances = api.balances()
        val cards = api.children().map { child ->
            val accounts = balances.accounts.filter { it.owner == child.id }
            // This week and next: the first payable Sunday not yet posted is the next allowance.
            val next = api.schedule(child.id, past = 1, next = 1).firstOrNull { it.payable && !it.posted }
            ChildCard(child, accounts.firstOrNull { it.type == "spending" }, accounts.firstOrNull { it.type == "savings" }, next)
        }
        model.addAttribute("dashboard", Dashboard(balances.asOf, cards))
        return "dashboard"
    }

    @GetMapping("/ledger")
    fun ledger(
        @RequestParam(required = false) owner: String?,
        @RequestParam(required = false) type: String?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
        @RequestParam(required = false) kind: String?,
        @RequestParam(required = false) q: String?,
        @RequestParam(defaultValue = "true") includeVoid: Boolean,
        @RequestParam(defaultValue = "0") page: Int,
        request: HttpServletRequest,
        model: Model,
    ): String {
        val filter = LedgerFilter(owner, type, from, to, kind, q, includeVoid, page.coerceAtLeast(0))
        model.addAttribute("ledger", LedgerPage(api.children(), filter, api.transactions(filter)))
        return request.view("ledger", "fragments/ledgerTable")
    }

    @GetMapping("/transactions/new")
    fun newTransaction(model: Model): String {
        model.addAttribute("children", api.children())
        // The API's today, not the UI's: the API's clock can be fixed for E2E runs (D-67).
        val today = api.balances().asOf
        model.addAttribute("form", FormState(mapOf("date" to today.toString(), "kind" to "deposit", "type" to "spending")))
        return "transactionNew"
    }

    /** Deposit or withdrawal; the kind sets the sign (D-71). */
    @PostMapping("/transactions")
    fun create(
        @RequestParam(required = false) owner: String?,
        @RequestParam(required = false) type: String?,
        @RequestParam(required = false) kind: String?,
        @RequestParam(required = false) date: String?,
        @RequestParam(required = false) description: String?,
        @RequestParam(required = false) amount: String?,
        @RequestParam(required = false) acknowledgeNegativeBalance: String?,
        request: HttpServletRequest,
        response: HttpServletResponse,
        model: Model,
    ): String {
        val values = mapOf("owner" to owner, "type" to type, "kind" to kind, "date" to date, "description" to description, "amount" to amount)
        val form = Forms.submit(values, response) {
            val body = CreateTransaction(
                owner = Forms.required(owner, "Child"),
                type = Forms.required(type, "Account"),
                date = Forms.date(date, "Date"),
                description = Forms.required(description, "Description"),
                amount = Forms.amount(amount, "Amount"),
                kind = Forms.required(kind, "Kind"),
                acknowledgeNegativeBalance = Forms.ack(acknowledgeNegativeBalance),
            )
            val result = api.createTransaction(body)
            FormState(done = "Posted.", transactions = result.transactions, warnings = result.warnings)
        }.let { if (it.done != null) it.copy(values = it.values - "description" - "amount") else it } // no accidental re-post
        model.addAttribute("children", api.children())
        model.addAttribute("form", form)
        return request.view("transactionNew", "fragments/transactionForm")
    }

    @GetMapping("/transactions/{id}")
    fun transaction(@PathVariable id: String, model: Model): String {
        model.addAttribute("detail", detail(id))
        model.addAttribute("form", FormState())
        return "transaction"
    }

    /** Date, description and the signed amount (D-71). */
    @PostMapping("/transactions/{id}/edit")
    fun edit(
        @PathVariable id: String,
        @RequestParam(required = false) date: String?,
        @RequestParam(required = false) description: String?,
        @RequestParam(required = false) amount: String?,
        @RequestParam(required = false) acknowledgeNegativeBalance: String?,
        request: HttpServletRequest,
        response: HttpServletResponse,
        model: Model,
    ): String {
        val values = mapOf("date" to date, "description" to description, "amount" to amount)
        val form = Forms.submit(values, response) {
            val body = EditTransaction(
                date = Forms.date(date, "Date"),
                description = Forms.required(description, "Description"),
                amount = Forms.amount(amount, "Amount"),
                acknowledgeNegativeBalance = Forms.ack(acknowledgeNegativeBalance),
            )
            val result = api.editTransaction(uuid(id), body)
            FormState(done = "Saved.", transactions = result.transactions, warnings = result.warnings)
        }
        return panel(id, form, request, model)
    }

    @PostMapping("/transactions/{id}/void")
    fun void(
        @PathVariable id: String,
        @RequestParam(required = false) acknowledgeNegativeBalance: String?,
        request: HttpServletRequest,
        response: HttpServletResponse,
        model: Model,
    ): String {
        val form = Forms.submit(mapOf("void" to "true"), response) {
            val result = api.voidTransaction(uuid(id), Forms.ack(acknowledgeNegativeBalance))
            FormState(done = "Voided.", transactions = result.transactions, warnings = result.warnings)
        }
        return panel(id, form, request, model)
    }

    private fun panel(id: String, form: FormState, request: HttpServletRequest, model: Model): String {
        model.addAttribute("detail", detail(id))
        model.addAttribute("form", form)
        return request.view("transaction", "fragments/transactionPanel")
    }

    private fun detail(id: String) = uuid(id).let { TransactionDetail(api.transaction(it), api.history(it)) }

    /** Anything that isn't an id is simply not found, like an id the user can't see (D-32). */
    private fun uuid(id: String) = runCatching { UUID.fromString(id).toString() }.getOrNull()
        ?: throw ApiException(404, "not-found", "transaction $id not found")
}
