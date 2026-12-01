package kinderledger.ui.web

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import kinderledger.ui.api.CreateExpense
import kinderledger.ui.api.LedgerApiClient
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestParam

/** Add expense, for contributors and the admin (D-89): a Spending withdrawal for a child. */
@Controller
class ExpenseController(private val api: LedgerApiClient) {

    @GetMapping("/expenses/new")
    fun newExpense(@RequestParam(required = false) owner: String?, model: Model): String {
        model.addAttribute("children", api.children())
        // The API's today, not the UI's: the API's clock can be fixed for E2E runs (D-67).
        val values = buildMap { put("date", api.balances().asOf.toString()); owner?.let { put("owner", it) } }
        model.addAttribute("form", FormState(values))
        return "expenseNew"
    }

    @PostMapping("/expenses")
    fun create(
        @RequestParam(required = false) owner: String?,
        @RequestParam(required = false) date: String?,
        @RequestParam(required = false) description: String?,
        @RequestParam(required = false) amount: String?,
        @RequestParam(required = false) acknowledgeNegativeBalance: String?,
        request: HttpServletRequest,
        response: HttpServletResponse,
        model: Model,
    ): String {
        val values = mapOf("owner" to owner, "date" to date, "description" to description, "amount" to amount)
        val form = Forms.submit(values, response) {
            val body = CreateExpense(
                owner = Forms.required(owner, "Child"),
                date = Forms.date(date, "Date"),
                description = Forms.required(description, "Description"),
                amount = Forms.amount(amount, "Amount"),
                acknowledgeNegativeBalance = Forms.ack(acknowledgeNegativeBalance),
            )
            val result = api.createExpense(body)
            FormState(done = "Expense posted.", transactions = result.transactions, warnings = result.warnings)
        }.let { if (it.done != null) it.copy(values = it.values - "description" - "amount") else it } // no accidental re-post
        model.addAttribute("children", api.children())
        model.addAttribute("form", form)
        return request.view("expenseNew", "fragments/expenseForm")
    }
}
