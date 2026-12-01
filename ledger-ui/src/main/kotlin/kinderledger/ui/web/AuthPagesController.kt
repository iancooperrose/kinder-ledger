package kinderledger.ui.web

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import kinderledger.ui.api.ApiException
import kinderledger.ui.api.LedgerApiClient
import kinderledger.ui.security.SessionUser
import org.springframework.http.HttpStatus
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.web.context.SecurityContextRepository
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam

@Controller
class AuthPagesController(private val api: LedgerApiClient, private val contextRepository: SecurityContextRepository) {

    @GetMapping("/login")
    fun login(request: HttpServletRequest, model: Model): String {
        if (SecurityContextHolder.getContext().authentication?.principal is SessionUser) return "redirect:/"
        // Flags without values (`/login?error`), set by the security config and PageAdvice.
        val flags = request.queryString.orEmpty().split('&').map { it.substringBefore('=') }.toSet()
        model.addAttribute(
            "message",
            when {
                "error" in flags -> "Sign-in failed. Check your username and password. A single-use password works for one sign-in and expires; ask ian for a new one."
                "unavailable" in flags -> "The ledger service isn't answering. Try again in a minute."
                "expired" in flags -> "Your session ended. Please sign in again."
                "logout" in flags -> "You're signed out."
                else -> null
            },
        )
        return "login"
    }

    @GetMapping("/password")
    fun password(model: Model): String {
        model.addAttribute("error", null)
        return "password"
    }

    /** The API returns a fresh token without the password-change flag; it replaces the one in the session. */
    @PostMapping("/password")
    fun changePassword(
        @RequestParam(required = false) currentPassword: String?,
        @RequestParam newPassword: String,
        @RequestParam confirmPassword: String,
        request: HttpServletRequest,
        response: HttpServletResponse,
        model: Model,
    ): String {
        val error = if (newPassword != confirmPassword) {
            "The new passwords don't match."
        } else {
            try {
                // The first change after a single-use sign-in sends no current password: the API has already cleared it (D-91).
                val pending = (SecurityContextHolder.getContext().authentication?.principal as? SessionUser)?.mustChangePassword == true
                val token = api.changePassword(if (pending) null else currentPassword.orEmpty(), newPassword)
                val context = SecurityContextHolder.getContext().apply { authentication = SessionUser.of(token).toAuthentication() }
                contextRepository.saveContext(context, request, response)
                return "redirect:/"
            } catch (e: ApiException) {
                if (e.status != 400) throw e
                e.detail.replaceFirstChar { it.uppercase() } + "."
            }
        }
        response.status = HttpStatus.UNPROCESSABLE_CONTENT.value()
        model.addAttribute("error", error)
        return "password"
    }

    /** Spring Security forwards denied requests here with their own method, so this answers any method. */
    @RequestMapping("/forbidden")
    fun forbidden(response: HttpServletResponse, model: Model): String {
        response.status = HttpStatus.FORBIDDEN.value()
        model.addAttribute("status", 403)
        model.addAttribute("title", "Not allowed")
        model.addAttribute("message", "Your account can't do that.")
        return "error"
    }
}
