package kinderledger.ui.web

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import kinderledger.ui.api.AdjustmentRequest
import kinderledger.ui.api.LedgerApiClient
import kinderledger.ui.api.LedgerFilter
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestParam
import java.time.LocalDate

/** Admin pages (plan §6). The security rules keep everyone else out; the API checks again. */
@Controller
class AdminPagesController(private val api: LedgerApiClient) {

    @GetMapping("/admin/adjust")
    fun adjustPage(model: Model): String {
        model.addAttribute("children", api.children())
        model.addAttribute("form", FormState(mapOf("asOf" to api.balances().asOf.toString(), "type" to "spending")))
        return "admin/adjust"
    }

    /** Audit: posts verified − computed as `Audit (reconciliation)`; a 0 difference posts nothing (D-04). */
    @PostMapping("/admin/adjust")
    fun adjust(
        @RequestParam(required = false) owner: String?,
        @RequestParam(required = false) type: String?,
        @RequestParam(required = false) asOf: String?,
        @RequestParam(required = false) verifiedBalance: String?,
        @RequestParam(required = false) acknowledgeNegativeBalance: String?,
        request: HttpServletRequest,
        response: HttpServletResponse,
        model: Model,
    ): String {
        val values = mapOf("owner" to owner, "type" to type, "asOf" to asOf, "verifiedBalance" to verifiedBalance)
        val form = Forms.submit(values, response) {
            val r = api.adjust(
                AdjustmentRequest(
                    owner = Forms.required(owner, "Child"),
                    type = Forms.required(type, "Account"),
                    asOf = Forms.date(asOf, "As of"),
                    verifiedBalance = Forms.amount(verifiedBalance, "Verified balance"),
                    acknowledgeNegativeBalance = Forms.ack(acknowledgeNegativeBalance),
                ),
            )
            val summary = "Computed ${Fmt.money(r.computedBalance)}, verified ${Fmt.money(r.verifiedBalance)}, difference ${Fmt.money(r.difference)}."
            FormState(
                done = if (r.transactions.isEmpty()) "$summary Nothing to post." else summary,
                transactions = r.transactions,
                warnings = r.warnings,
            )
        }
        model.addAttribute("children", api.children())
        model.addAttribute("form", form)
        return request.view("admin/adjust", "fragments/adjustForm")
    }

    @GetMapping("/admin/interest")
    fun interestPage(model: Model): String {
        model.addAttribute("children", api.children())
        model.addAttribute("form", FormState())
        return "admin/interest"
    }

    /** Manual post for a month (D-69); `replace` voids the month's interest row first. */
    @PostMapping("/admin/interest")
    fun postInterest(
        @RequestParam(required = false) owner: String?,
        @RequestParam(required = false) month: String?,
        @RequestParam(required = false) replace: String?,
        request: HttpServletRequest,
        response: HttpServletResponse,
        model: Model,
    ): String {
        val form = Forms.submit(mapOf("owner" to owner, "month" to month, "replace" to replace), response) {
            val r = api.postInterest(Forms.required(owner, "Child"), Forms.required(month, "Month"), replace == "true")
            FormState(done = if (r.transactions.isEmpty()) "Nothing posted." else "Posted.", transactions = r.transactions, warnings = r.warnings)
        }
        model.addAttribute("children", api.children())
        model.addAttribute("form", form)
        return request.view("admin/interest", "fragments/interestForm")
    }

    @GetMapping("/admin/settings")
    fun settings(model: Model): String {
        model.addAttribute("settings", api.interestSettings())
        model.addAttribute("form", FormState())
        return "admin/settings"
    }

    /** Market monthly rate, 0.0000–0.1000 (D-70). Blank clears it. */
    @PostMapping("/admin/settings")
    fun saveSettings(
        @RequestParam(required = false) marketMonthlyRate: String?,
        request: HttpServletRequest,
        response: HttpServletResponse,
        model: Model,
    ): String {
        val form = Forms.submit(mapOf("marketMonthlyRate" to marketMonthlyRate), response) {
            api.setMarketRate(marketMonthlyRate?.trim()?.takeIf { it.isNotEmpty() })
            FormState(done = "Saved. The next catch-up uses it.")
        }
        model.addAttribute("settings", api.interestSettings())
        model.addAttribute("form", form)
        return request.view("admin/settings", "fragments/settingsForm")
    }

    @GetMapping("/admin/users")
    fun users(model: Model): String {
        model.addAttribute("users", api.users())
        model.addAttribute("form", FormState())
        return "admin/users"
    }

    /** Issues a single-use password: it works for one sign-in, until it expires (D-37, D-91). The API calls it a temporary password. */
    @PostMapping("/admin/users/{username}/password")
    fun temporaryPassword(
        @PathVariable username: String,
        @RequestParam(required = false) temporaryPassword: String?,
        request: HttpServletRequest,
        response: HttpServletResponse,
        model: Model,
    ): String {
        val form = Forms.submit(mapOf("username" to username), response) {
            api.setTemporaryPassword(username, Forms.required(temporaryPassword, "Single-use password"))
            val until = api.users().firstOrNull { it.username == username }?.singleUseExpiresAt
            FormState(done = "Single-use password set for $username. It works once" + (until?.let { ", until ${Fmt.instant(it)}" } ?: "") + ".")
        }
        return usersFragment(form, request, model)
    }

    /** CONTRIBUTOR or READ_ALL, for the adults only; the user signs in again (D-62, D-102). */
    @PostMapping("/admin/users/{username}/role")
    fun role(
        @PathVariable username: String,
        @RequestParam(required = false) role: String?,
        request: HttpServletRequest,
        response: HttpServletResponse,
        model: Model,
    ): String {
        val form = Forms.submit(mapOf("username" to username), response) {
            val r = Forms.required(role, "Role")
            api.setRole(username, r)
            FormState(done = "$username is now $r. They need to sign in again.")
        }
        return usersFragment(form, request, model)
    }

    /** Takes effect at once; the admin can't be disabled (D-73). */
    @PostMapping("/admin/users/{username}/enabled")
    fun enabled(
        @PathVariable username: String,
        @RequestParam enabled: Boolean,
        request: HttpServletRequest,
        response: HttpServletResponse,
        model: Model,
    ): String {
        val form = Forms.submit(mapOf("username" to username), response) {
            api.setEnabled(username, enabled)
            FormState(done = "$username ${if (enabled) "enabled" else "disabled"}.")
        }
        return usersFragment(form, request, model)
    }

    private fun usersFragment(form: FormState, request: HttpServletRequest, model: Model): String {
        model.addAttribute("users", api.users())
        model.addAttribute("form", form)
        return request.view("admin/users", "fragments/usersTable")
    }

    @GetMapping("/admin/status")
    fun status(model: Model): String {
        model.addAttribute("status", api.status())
        model.addAttribute("catchUp", null)
        return "admin/status"
    }

    /** Allowance and interest catch-up (D-44); a dry run shows the rows without posting them (rec 28). */
    @PostMapping("/admin/catch-up")
    fun catchUp(@RequestParam(defaultValue = "true") dryRun: Boolean, request: HttpServletRequest, model: Model): String {
        model.addAttribute("catchUp", api.catchUp(dryRun))
        model.addAttribute("status", api.status())
        return request.view("admin/status", "fragments/catchUp")
    }

    @GetMapping("/export")
    fun exportPage(model: Model): String {
        model.addAttribute("children", api.children())
        return "export"
    }

    /** Passes the API's CSV through unchanged (D-72). Void rows are included unless excluded. */
    @GetMapping("/export.csv")
    fun export(
        @RequestParam(required = false) owner: String?,
        @RequestParam(required = false) type: String?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
        @RequestParam(required = false) kind: String?,
        @RequestParam(defaultValue = "true") includeVoid: Boolean,
    ): ResponseEntity<ByteArray> = api.export(LedgerFilter(owner, type, from, to, kind, null, includeVoid))
}
