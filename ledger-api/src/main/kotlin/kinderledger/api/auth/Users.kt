package kinderledger.api.auth

import kinderledger.domain.Owner
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.stereotype.Repository
import java.time.Instant

/** Roles from D-30. */
enum class Role { ADMIN, CONTRIBUTOR, READ_ALL, READ_OWN }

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
    /** Tokens must carry this version (R-31, D-62). */
    val tokenVersion: Int = 0,
    /** A single-use password (D-91): it works for one sign-in and expires. The flags stay until the user's own change. */
    val passwordSingleUse: Boolean = false,
    val passwordIssuedAt: Instant? = null,
)

/** The caller, taken from the JWT claims (plan Phase 4). */
data class CurrentUser(val username: String, val role: Role, val owner: Owner?) {
    val isAdmin get() = role == Role.ADMIN
    /** ADMIN and CONTRIBUTOR may post expenses (D-89). */
    val canAddExpense get() = role == Role.ADMIN || role == Role.CONTRIBUTOR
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
                    tokenVersion = rs.getInt("token_version"),
                    passwordSingleUse = rs.getBoolean("password_single_use"),
                    passwordIssuedAt = rs.getTimestamp("password_issued_at")?.toInstant(),
                )
            }
            .optional().orElse(null)

    fun findAll(): List<AppUser> =
        jdbc.sql("select username from app_user order by case role when 'ADMIN' then 0 when 'CONTRIBUTOR' then 1 when 'READ_ALL' then 2 else 3 end, username")
            .query { rs, _ -> rs.getString(1)!! }.list().map { find(it)!! }

    fun setEnabled(username: String, enabled: Boolean): Boolean =
        jdbc.sql("update app_user set enabled = ?, updated_at = now() where username = ?").params(enabled, username).update() == 1

    /**
     * Sets the password and bumps the token version, which cancels every earlier token (D-62).
     * A single-use password carries its issue time for the expiry check (D-91).
     */
    fun setPassword(username: String, hash: String, mustChange: Boolean, singleUse: Boolean = false, issuedAt: Instant? = null): Boolean =
        jdbc.sql(
            "update app_user set password_hash = ?, must_change_password = ?, password_single_use = ?, password_issued_at = ?, " +
                "token_version = token_version + 1, updated_at = now() where username = ?",
        )
            .param(hash).param(mustChange).param(singleUse).param(issuedAt?.let(java.sql.Timestamp::from)).param(username)
            .update() == 1

    /**
     * Clears the hash of a single-use password at its one sign-in. Compare-and-set, so of two racing
     * sign-ins exactly one gets `true`. The token version stays, so the token issued next is valid.
     */
    fun consumeSingleUse(username: String, hash: String): Boolean =
        jdbc.sql("update app_user set password_hash = null, updated_at = now() where username = ? and password_hash = ? and password_single_use")
            .params(username, hash)
            .update() == 1

    /** Changes the role and bumps the token version, so the user signs in again. */
    fun setRole(username: String, role: Role): Boolean =
        jdbc.sql("update app_user set role = ?, token_version = token_version + 1, updated_at = now() where username = ?")
            .params(role.name, username)
            .update() == 1
}

/** The token's subject; every token the API issues has one. */
val Jwt.username: String get() = subject ?: error("token has no subject")
