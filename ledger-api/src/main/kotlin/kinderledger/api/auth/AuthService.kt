package kinderledger.api.auth

import kinderledger.api.ledger.AuditService
import kinderledger.api.ledger.SystemEvents
import org.slf4j.LoggerFactory
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.annotation.Order
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant

class LoginFailedException : RuntimeException("invalid username or password")
class InvalidPasswordException(message: String) : RuntimeException(message)
class CannotDisableAdminException : RuntimeException("the admin account can't be disabled")
class UserNotFoundException(val username: String) : RuntimeException("user $username not found")
class CannotChangeAdminRoleException : RuntimeException("the admin's role can't be changed")
class InvalidRoleChangeException(message: String) : RuntimeException(message)

/** Passwords are 8–72 bytes (72 is bcrypt's limit). D-61. */
object PasswordPolicy {
    fun check(password: String) {
        val bytes = password.toByteArray().size
        if (password.isBlank() || password.length < 8) throw InvalidPasswordException("password must be at least 8 characters")
        if (bytes > 72) throw InvalidPasswordException("password must be at most 72 bytes")
    }
}

@Configuration
class PasswordConfig {
    @Bean
    fun passwordEncoder(properties: AuthProperties): PasswordEncoder = BCryptPasswordEncoder(properties.bcryptCost)
}

@Service
class AuthService(
    private val users: UserRepository,
    private val encoder: PasswordEncoder,
    private val tokens: TokenService,
    private val audit: AuditService,
    private val properties: AuthProperties,
) {
    /** Real UTC time, never the ledger clock: single-use passwords expire in real time (D-91). */
    private val clock: Clock = Clock.systemUTC()

    /** Checked when the user is unknown or has no password, so every failed login costs one bcrypt check. */
    private val dummyHash = encoder.encode("kinder-ledger-no-such-user")!!

    /**
     * A single-use password (D-91) is cleared by its first successful sign-in, and fails once it has expired.
     * @throws LoginFailedException with the same message for every reason (unknown, no password, disabled, wrong, used, expired).
     */
    fun login(username: String, password: String): Pair<AppUser, IssuedToken> {
        val name = normalise(username)
        val user = users.find(name)
        val hash = user?.passwordHash?.takeIf { user.enabled }
        val matches = encoder.matches(password, hash ?: dummyHash)
        if (user == null || hash == null || !matches) throw LoginFailedException()
        if (user.passwordSingleUse) {
            val issuedAt = user.passwordIssuedAt
            if (issuedAt == null || !clock.instant().isBefore(properties.singleUseExpiry(issuedAt))) throw LoginFailedException()
            if (!users.consumeSingleUse(user.username, hash)) throw LoginFailedException()
        }
        val current = users.find(user.username)!!
        return current to tokens.issue(current)
    }

    /**
     * [pending] is true for a token issued while a password change is required. The first change after a
     * single-use sign-in needs no current password: the hash is already gone (D-91). Anything else must give it.
     */
    fun changePassword(username: String, current: String?, new: String, pending: Boolean): Pair<AppUser, IssuedToken> {
        val user = users.find(username) ?: throw UserNotFoundException(username)
        val firstChange = pending && user.mustChangePassword && user.passwordHash == null
        if (firstChange) {
            PasswordPolicy.check(new)
        } else {
            if (current == null || user.passwordHash == null || !encoder.matches(current, user.passwordHash)) throw InvalidPasswordException("current password is wrong")
            PasswordPolicy.check(new)
            if (new == current) throw InvalidPasswordException("new password must be different from the current one")
        }
        users.setPassword(username, encoder.encode(new)!!, mustChange = false, singleUse = false, issuedAt = null)
        audit.recordRaw(username, "user_password_changed", null, null, null, """{"username":"$username"}""")
        val updated = users.find(username)!!
        return updated to tokens.issue(updated)
    }

    /** Admin issues a single-use password: one sign-in, then a new password of the user's own (D-37, D-91). */
    fun issueSingleUsePassword(actor: String, username: String, password: String) {
        val target = users.find(normalise(username)) ?: throw UserNotFoundException(username)
        PasswordPolicy.check(password)
        val now = clock.instant()
        users.setPassword(target.username, encoder.encode(password)!!, mustChange = true, singleUse = true, issuedAt = now)
        audit.recordRaw(actor, "user_password_set", null, null, null, """{"username":"${target.username}","expiresAt":"${properties.singleUseExpiry(now)}"}""")
    }

    /** Only CONTRIBUTOR and READ_ALL swap; ian and the children keep their roles. The user signs in again (D-62). */
    fun setRole(actor: String, username: String, role: Role): AppUser {
        val target = users.find(normalise(username)) ?: throw UserNotFoundException(username)
        if (target.username == AdminBootstrap.ADMIN) throw CannotChangeAdminRoleException()
        if (target.role == Role.READ_OWN) throw InvalidRoleChangeException("a child's role can't be changed")
        if (role == Role.ADMIN || role == Role.READ_OWN) throw InvalidRoleChangeException("role must be CONTRIBUTOR or READ_ALL")
        if (target.role == role) return target
        users.setRole(target.username, role)
        audit.recordRaw(
            actor, "user_role_changed", null, null,
            """{"username":"${target.username}","role":"${target.role.name}"}""",
            """{"username":"${target.username}","role":"${role.name}"}""",
        )
        return users.find(target.username)!!
    }

    /** Enable or disable a login (takes effect on the next call, D-62). The admin can't be disabled. */
    fun setEnabled(actor: String, username: String, enabled: Boolean): AppUser {
        val target = users.find(normalise(username)) ?: throw UserNotFoundException(username)
        if (target.username == AdminBootstrap.ADMIN && !enabled) throw CannotDisableAdminException()
        users.setEnabled(target.username, enabled)
        audit.recordRaw(actor, if (enabled) "user_enabled" else "user_disabled", null, null, null, """{"username":"${target.username}"}""")
        return users.find(target.username)!!
    }

    private fun normalise(username: String) = username.trim().lowercase()
}

/** Sets ian's single-use password from ADMIN_INITIAL_PASSWORD whenever ian has none, or his unused one has expired (D-37, D-58, D-99). */
@Component
@Order(-1)
class AdminBootstrap(
    private val users: UserRepository,
    private val encoder: PasswordEncoder,
    private val properties: AuthProperties,
    private val events: SystemEvents,
) : ApplicationRunner {
    private val log = LoggerFactory.getLogger(javaClass)
    private val clock: Clock = Clock.systemUTC()

    override fun run(args: ApplicationArguments) {
        val ian = users.find(ADMIN) ?: return
        val now = clock.instant()
        val expired = ian.passwordSingleUse && ian.passwordIssuedAt?.let { !now.isBefore(properties.singleUseExpiry(it)) } != false
        if (ian.passwordHash != null && !expired) return
        if (properties.adminInitialPassword.isBlank()) {
            log.warn("User {} has no password and ADMIN_INITIAL_PASSWORD is not set; nobody can log in as admin", ADMIN)
            events.record("auth", "warning", "admin has no password and ADMIN_INITIAL_PASSWORD is not set")
            return
        }
        PasswordPolicy.check(properties.adminInitialPassword)
        users.setPassword(ADMIN, encoder.encode(properties.adminInitialPassword)!!, mustChange = true, singleUse = true, issuedAt = now)
        events.record("auth", "ok", "admin password set from ADMIN_INITIAL_PASSWORD")
        log.info("Set {}'s initial password from ADMIN_INITIAL_PASSWORD; single-use; it must be changed at first login", ADMIN)
    }

    companion object {
        const val ADMIN = "ian"
    }
}
