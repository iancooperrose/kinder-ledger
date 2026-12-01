package kinderledger.ui.security

import kinderledger.ui.api.TokenResponse
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.Authentication
import org.springframework.security.core.authority.SimpleGrantedAuthority
import java.io.Serializable
import java.time.Instant

/**
 * The signed-in user, kept in the server-side HTTP session together with the API token (plan §6).
 * The token never reaches the browser.
 */
data class SessionUser(
    val username: String,
    val role: String,
    val owner: String?,
    val ownerName: String?,
    val mustChangePassword: Boolean,
    val token: String,
    val expiresAt: Instant,
) : Serializable {
    val isAdmin get() = role == ADMIN

    /** ADMIN and CONTRIBUTOR may add expenses (D-89). */
    val canAddExpense get() = role == ADMIN || role == CONTRIBUTOR

    fun toAuthentication(): Authentication =
        UsernamePasswordAuthenticationToken.authenticated(this, null, listOf(SimpleGrantedAuthority("ROLE_$role")))

    override fun toString() = "SessionUser($username, $role)"

    companion object {
        const val ADMIN = "ADMIN"
        const val CONTRIBUTOR = "CONTRIBUTOR"

        fun of(r: TokenResponse) = SessionUser(r.user.username, r.user.role, r.user.owner, r.user.ownerName, r.user.mustChangePassword, r.token, r.expiresAt)
    }
}
