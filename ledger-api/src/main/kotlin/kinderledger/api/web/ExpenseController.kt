package kinderledger.api.web

import kinderledger.api.admin.TransactionService
import kinderledger.api.auth.CurrentUser
import kinderledger.domain.AccountType
import kinderledger.domain.Kind
import org.springframework.http.HttpStatus
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.time.LocalDate

/** `amount` is positive; an expense is always a Spending withdrawal (D-89). */
data class ExpenseRequest(
    val owner: String,
    val date: LocalDate,
    val description: String,
    val amount: String,
    val acknowledgeNegativeBalance: Boolean = false,
)

/**
 * A contributor's (or ian's) expense: a Spending withdrawal for a child. It goes through the same service as
 * an admin entry, so the sign rule (D-71), the date and description rules and the D-51 negative-balance flow
 * all apply, and the audit event and the commit name the caller.
 */
@RestController
@RequestMapping("/api/v1")
class ExpenseController(private val transactions: TransactionService) {

    @PostMapping("/expenses")
    @ResponseStatus(HttpStatus.CREATED)
    fun create(@AuthenticationPrincipal jwt: Jwt, @RequestBody body: ExpenseRequest): WriteView {
        val result = transactions.create(
            CurrentUser.of(jwt).username, parseOwner(body.owner), AccountType.SPENDING, body.date, body.description,
            parseMoney(body.amount), Kind.WITHDRAWAL, body.acknowledgeNegativeBalance,
        )
        return WriteView(result.rows.map(TransactionView::of), result.warnings.map(WarningView::of))
    }
}
