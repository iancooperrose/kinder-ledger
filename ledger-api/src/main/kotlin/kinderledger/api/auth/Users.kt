package kinderledger.api.auth

import kinderledger.domain.Owner
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.stereotype.Repository
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

/** Roles from D-30. */
enum class Role { ADMIN, READ_ALL, READ_OWN }

/** Which children a user may see (D-30, D-32). */
sealed interface Scope {
    fun allows(owner: Owner): Boolean

    data object All : Scope {
        override fun allows(owner: Owner) = true
    }

    data class OwnerOnly(val owner: Owner) : Scope {
        override fun allows(owner: Owner) = owner == this.owner
    }
}

data class AppUser(
    val username: String,
    val passwordHash: String?,
    val role: Role,
    val owner: Owner?,
    val mustChangePassword: Boolean,
    val enabled: Boolean,
    /** Tokens issued before this are no longer accepted (R-31). */
    val tokensValidAfter: Instant? = null,
)

/** The caller, taken from the JWT claims (plan Phase 4). */
data class CurrentUser(val username: String, val role: Role, val owner: Owner?) {
    val isAdmin get() = role == Role.ADMIN
    val scope: Scope
        get() = when (role) {
            Role.READ_OWN -> Scope.OwnerOnly(owner ?: error("READ_OWN user $username has no owner"))
            else -> Scope.All
        }

    companion object {
        fun of(jwt: Jwt) = CurrentUser(
            username = jwt.username,
            role = Role.valueOf(jwt.getClaimAsString(TokenService.ROLE) ?: error("token has no role")),
            owner = jwt.getClaimAsString(TokenService.OWNER)?.let { Owner.bySlug(it) },
        )
    }
}

@Repository
class UserRepository(private val jdbc: JdbcClient) {

    fun find(username: String): AppUser? =
        jdbc.sql("select * from app_user where username = ?").param(username)
            .query { rs, _ ->
                AppUser(
                    username = rs.getString("username"),
                    passwordHash = rs.getString("password_hash"),
                    role = Role.valueOf(rs.getString("role")),
                    owner = rs.getString("owner_id")?.let { Owner.bySlug(it) },
                    mustChangePassword = rs.getBoolean("must_change_password"),
                    enabled = rs.getBoolean("enabled"),
                    tokensValidAfter = rs.getObject("tokens_valid_after", OffsetDateTime::class.java)?.toInstant(),
                )
            }
            .optional().orElse(null)

    /** Sets the password and cancels every token issued before [at] (whole seconds, like JWT `iat`). */
    fun setPassword(username: String, hash: String, mustChange: Boolean, at: Instant): Boolean =
        jdbc.sql("update app_user set password_hash = ?, must_change_password = ?, tokens_valid_after = ?, updated_at = now() where username = ?")
            .params(hash, mustChange, OffsetDateTime.ofInstant(at.truncatedTo(ChronoUnit.SECONDS), ZoneOffset.UTC), username)
            .update() == 1
}

/** The token's subject; every token the API issues has one. */
val Jwt.username: String get() = subject ?: error("token has no subject")
