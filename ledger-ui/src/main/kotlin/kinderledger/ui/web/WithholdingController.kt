package kinderledger.ui.web

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import kinderledger.ui.api.ApiException
import kinderledger.ui.api.LedgerApiClient
import kinderledger.ui.security.isHtmx
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestParam
import java.time.LocalDate

/** Past 8 and next 8 Sundays per child (plan §6); admins set full / half / none with a reason (D-22). */
@Controller
class WithholdingController(private val api: LedgerApiClient) {

    @GetMapping("/withholding")
    fun withholding(model: Model): String {
        model.addAttribute("children", api.children().map { WithholdingChild(it, api.schedule(it.id)) })
        return "withholding"
    }

    /** `full` clears the override; `half` and `none` set it. Posted even below $0, with a warning (D-66). */
    @PostMapping("/withholding/{owner}/{sunday}")
    fun set(
        @PathVariable owner: String,
        @PathVariable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) sunday: LocalDate,
        @RequestParam mode: String,
        @RequestParam(required = false) reason: String?,
        request: HttpServletRequest,
        response: HttpServletResponse,
        model: Model,
    ): String {
        val form = Forms.submit(mapOf("sunday" to sunday.toString(), "mode" to mode, "reason" to reason), response) {
            val change = if (mode == "full") {
                api.clearOverride(owner, sunday)
            } else {
                api.setOverride(owner, sunday, mode, Forms.required(reason, "A reason"))
            }
            FormState(done = "${Fmt.date(sunday)}: $mode.", transactions = change.transactions, warnings = change.warnings)
        }
        val child = api.children().firstOrNull { it.id == owner } ?: throw ApiException(404, "not-found", "child $owner not found")
        model.addAttribute("child", WithholdingChild(child, api.schedule(owner), form))
        return if (request.isHtmx()) "fragments/withholdingChild" else "redirect:/withholding"
    }
}
