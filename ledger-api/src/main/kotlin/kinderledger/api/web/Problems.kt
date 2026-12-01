package kinderledger.api.web

import kinderledger.api.allowance.OverrideNotAllowedException
import kinderledger.api.auth.CannotChangeAdminRoleException
import kinderledger.api.auth.CannotDisableAdminException
import kinderledger.api.auth.InvalidRoleChangeException
import kinderledger.api.auth.InvalidPasswordException
import kinderledger.api.interest.InterestNotAllowedException
import kinderledger.api.auth.LoginFailedException
import kinderledger.api.auth.UserNotFoundException
import kinderledger.api.ledger.InvalidChangeException
import kinderledger.api.ledger.NegativeBalanceException
import kinderledger.api.ledger.TransactionNotFoundException
import org.springframework.http.HttpStatus
import org.springframework.http.ProblemDetail
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler
import java.net.URI

/** RFC 9457 problems with a stable `type` (plan §5): `urn:kinder-ledger:<code>`. */
object Problems {
    fun type(code: String): URI = URI.create("urn:kinder-ledger:$code")

    fun of(status: HttpStatus, code: String, detail: String): ProblemDetail =
        ProblemDetail.forStatusAndDetail(status, detail).apply {
            this.type = Problems.type(code)
            this.title = status.reasonPhrase
        }

    /** Same fields as [of], for writers that can't use Spring's message converters (security handlers). */
    fun asMap(status: HttpStatus, code: String, detail: String) =
        mapOf("type" to type(code).toString(), "title" to status.reasonPhrase, "status" to status.value(), "detail" to detail)
}

class NotFoundException(message: String) : RuntimeException(message)
class BadRequestException(message: String) : RuntimeException(message)
class LedgerNotLoadedException : RuntimeException("the ledger is not loaded; see /actuator/health/readiness")

@RestControllerAdvice
class ApiExceptionHandler : ResponseEntityExceptionHandler() {

    private fun problem(status: HttpStatus, code: String, detail: String?) =
        ResponseEntity.status(status).body(Problems.of(status, code, detail ?: status.reasonPhrase))

    @ExceptionHandler(NotFoundException::class, TransactionNotFoundException::class, UserNotFoundException::class)
    fun notFound(e: RuntimeException) = problem(HttpStatus.NOT_FOUND, "not-found", e.message)

    @ExceptionHandler(BadRequestException::class)
    fun badRequest(e: BadRequestException) = problem(HttpStatus.BAD_REQUEST, "validation", e.message)

    @ExceptionHandler(InvalidPasswordException::class)
    fun invalidPassword(e: InvalidPasswordException) = problem(HttpStatus.BAD_REQUEST, "invalid-password", e.message)

    @ExceptionHandler(CannotDisableAdminException::class)
    fun cannotDisableAdmin(e: CannotDisableAdminException) = problem(HttpStatus.UNPROCESSABLE_CONTENT, "cannot-disable-admin", e.message)

    @ExceptionHandler(CannotChangeAdminRoleException::class)
    fun cannotChangeAdminRole(e: CannotChangeAdminRoleException) = problem(HttpStatus.UNPROCESSABLE_CONTENT, "cannot-change-admin-role", e.message)

    @ExceptionHandler(InvalidRoleChangeException::class)
    fun invalidRoleChange(e: InvalidRoleChangeException) = problem(HttpStatus.UNPROCESSABLE_CONTENT, "invalid-role-change", e.message)

    @ExceptionHandler(LoginFailedException::class)
    fun loginFailed(e: LoginFailedException) = problem(HttpStatus.UNAUTHORIZED, "unauthorized", e.message)

    @ExceptionHandler(InvalidChangeException::class)
    fun invalidChange(e: InvalidChangeException) = problem(HttpStatus.UNPROCESSABLE_CONTENT, "invalid-change", e.message)

    @ExceptionHandler(NegativeBalanceException::class)
    fun negativeBalance(e: NegativeBalanceException) =
        problem(HttpStatus.UNPROCESSABLE_CONTENT, "negative-balance", e.message).also { r ->
            r.body!!.setProperty("warnings", e.warnings.map { w -> mapOf("id" to w.id, "owner" to w.owner.slug, "date" to w.date, "balance" to w.balance.toString()) })
        }

    @ExceptionHandler(OverrideNotAllowedException::class)
    fun overrideNotAllowed(e: OverrideNotAllowedException) = problem(HttpStatus.UNPROCESSABLE_CONTENT, e.code, e.message)

    @ExceptionHandler(InterestNotAllowedException::class)
    fun interestNotAllowed(e: InterestNotAllowedException) = problem(HttpStatus.UNPROCESSABLE_CONTENT, e.code, e.message)

    @ExceptionHandler(IllegalArgumentException::class)
    fun illegalArgument(e: IllegalArgumentException) = problem(HttpStatus.BAD_REQUEST, "validation", e.message)

    @ExceptionHandler(NoSuchElementException::class)
    fun noSuchElement(e: NoSuchElementException) = problem(HttpStatus.NOT_FOUND, "not-found", e.message)

    @ExceptionHandler(LedgerNotLoadedException::class)
    fun notLoaded(e: LedgerNotLoadedException) = problem(HttpStatus.SERVICE_UNAVAILABLE, "ledger-not-loaded", e.message)
}
