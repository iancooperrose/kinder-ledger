package kinderledger.ui.web

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import kinderledger.ui.api.ApiException
import kinderledger.ui.security.SessionUser
import kinderledger.ui.security.isHtmx
import kinderledger.ui.security.redirectTo
import org.springframework.http.HttpStatus
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.web.csrf.CsrfToken
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.ControllerAdvice
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.ModelAttribute
import org.springframework.web.client.ResourceAccessException
import java.math.BigDecimal
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/** What every template needs: who is signed in, the CSRF token (plan §6) and the current path for the nav. */
data class PageContext(val user: SessionUser?, val csrf: CsrfToken?, val path: String) {
    val isAdmin get() = user?.isAdmin == true
    val canAddExpense get() = user?.canAddExpense == true
    val signedIn get() = user != null && !user.mustChangePassword
    val csrfParameter get() = csrf?.parameterName ?: "_csrf"
    val csrfToken get() = csrf?.token.orEmpty()

    fun active(prefix: String) = if (prefix == "/") path == "/" else path.startsWith(prefix)
}

/** Formatting shared by the templates. */
object Fmt {
    private val shortDate = DateTimeFormatter.ofPattern("EEE d MMM yyyy")

    /** `-3.00` → `−$3.00`. */
    fun money(amount: String?): String {
        if (amount.isNullOrBlank()) return ""
        val n = BigDecimal(amount)
        return (if (n.signum() < 0) "−$" else "$") + "%,.2f".format(n.abs())
    }

    fun negative(amount: String?) = amount?.startsWith("-") == true

    fun date(d: LocalDate) = d.format(shortDate)

    /** A moment, shown in UTC: single-use passwords expire in real time (D-91). */
    fun instant(i: java.time.Instant) = i.atOffset(java.time.ZoneOffset.UTC).format(DateTimeFormatter.ofPattern("EEE d MMM yyyy HH:mm")) + " UTC"

    fun type(code: String) = code.replaceFirstChar { it.uppercase() }

    fun kind(code: String) = code.replaceFirstChar { it.uppercase() }

    /** `0.0200` → `2.00%`. */
    fun percent(rate: String) = BigDecimal(rate).movePointRight(2).setScale(2).toPlainString() + "%"
}

val KINDS = listOf("opening", "allowance", "interest", "deposit", "withdrawal", "adjustment", "transfer")
val TYPES = listOf("spending", "savings")

/**
 * Returns the fragment for HTMX requests and the full page otherwise (plan §6). A history restore
 * (back button after `hx-push-url`, cache miss) needs the full page too.
 */
fun HttpServletRequest.view(page: String, fragment: String) =
    if (isHtmx() && getHeader("HX-History-Restore-Request") != "true") fragment else page

@ControllerAdvice
class PageAdvice {

    @ModelAttribute("ctx")
    fun context(request: HttpServletRequest): PageContext {
        val user = SecurityContextHolder.getContext().authentication?.principal as? SessionUser
        val csrf = request.getAttribute(CsrfToken::class.java.name) as? CsrfToken
        return PageContext(user, csrf, request.requestURI.removePrefix(request.contextPath))
    }

    /** The token expired or was revoked (D-62): sign out and start again (plan §6). */
    @ExceptionHandler(ApiException::class)
    fun api(e: ApiException, request: HttpServletRequest, response: HttpServletResponse, model: Model): String? {
        when {
            e.status == 401 -> {
                request.getSession(false)?.invalidate()
                SecurityContextHolder.clearContext()
                response.redirectTo(request, "/login?expired")
                return null
            }
            e.code == "password-change-required" -> {
                response.redirectTo(request, "/password")
                return null
            }
        }
        val status = when (e.status) {
            404 -> HttpStatus.NOT_FOUND
            403 -> HttpStatus.FORBIDDEN
            in 400..499 -> HttpStatus.UNPROCESSABLE_CONTENT
            else -> HttpStatus.BAD_GATEWAY
        }
        return error(request, response, model, status, e.detail)
    }

    @ExceptionHandler(ResourceAccessException::class)
    fun unreachable(request: HttpServletRequest, response: HttpServletResponse, model: Model) =
        error(request, response, model, HttpStatus.BAD_GATEWAY, "The ledger service isn't answering. Try again in a minute.")

    private fun error(request: HttpServletRequest, response: HttpServletResponse, model: Model, status: HttpStatus, message: String): String {
        response.status = status.value()
        if (request.isHtmx()) {
            // Errors go to the page's message area, not into whatever the request was aimed at.
            response.setHeader("HX-Retarget", "#flash")
            response.setHeader("HX-Reswap", "innerHTML")
        }
        model.addAttribute("ctx", context(request))
        model.addAttribute("status", status.value())
        model.addAttribute("title", if (status == HttpStatus.NOT_FOUND) "Not found" else status.reasonPhrase)
        model.addAttribute("message", if (status == HttpStatus.NOT_FOUND) "There's nothing here." else message)
        return request.view("error", "fragments/problem")
    }
}
