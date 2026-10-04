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

class LoginFailedException : RuntimeException("invalid username or password")
class InvalidPasswordException(message: String) : RuntimeException(message)
class CannotDisableAdminException : RuntimeException("the admin account can't be disabled")
class UserNotFoundException(val username: String) : RuntimeException("user $username not found")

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
) {
    /** Checked when the user is unknown or has no password, so every failed login costs one bcrypt check. */
    private val dummyHash = encoder.encode("kinder-ledger-no-such-user")!!

    /** @throws LoginFailedException with the same message for every reason (unknown, no password, disabled, wrong). */
    fun login(username: String, password: String): Pair<AppUser, IssuedToken> {
        val user = users.find(normalise(username))
        val hash = user?.passwordHash?.takeIf { user.enabled }
        val matches = encoder.matches(password, hash ?: dummyHash)
        if (user == null || hash == null || !matches) throw LoginFailedException()
        return user to tokens.issue(user)
    }

    fun changePassword(username: String, current: String, new: String): Pair<AppUser, IssuedToken> {
        val user = users.find(username) ?: throw UserNotFoundException(username)
        if (user.passwordHash == null || !encoder.matches(current, user.passwordHash)) throw InvalidPasswordException("current password is wrong")
        PasswordPolicy.check(new)
        if (new == current) throw InvalidPasswordException("new password must be different from the current one")
        users.setPassword(username, encoder.encode(new)!!, mustChange = false)
        audit.recordRaw(username, "user_password_changed", null, null, null, """{"username":"$username"}""")
        val updated = users.find(username)!!
        return updated to tokens.issue(updated)
    }

    /** Admin sets a temporary password; the user must change it at the next login (D-37). */
    fun setTemporaryPassword(actor: String, username: String, temporary: String) {
        val target = users.find(normalise(username)) ?: throw UserNotFoundException(username)
        PasswordPolicy.check(temporary)
        users.setPassword(target.username, encoder.encode(temporary)!!, mustChange = true)
        audit.recordRaw(actor, "user_password_set", null, null, null, """{"username":"${target.username}"}""")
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

/** Sets ian's password from ADMIN_INITIAL_PASSWORD whenever ian has none (D-37, D-58). */
@Component
@Order(-1)
class AdminBootstrap(
    private val users: UserRepository,
    private val encoder: PasswordEncoder,
    private val properties: AuthProperties,
    private val events: SystemEvents,
) : ApplicationRunner {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun run(args: ApplicationArguments) {
        val ian = users.find(ADMIN) ?: return
        if (ian.passwordHash != null) return
        if (properties.adminInitialPassword.isBlank()) {
            log.warn("User {} has no password and ADMIN_INITIAL_PASSWORD is not set; nobody can log in as admin", ADMIN)
            events.record("auth", "warning", "admin has no password and ADMIN_INITIAL_PASSWORD is not set")
            return
        }
        PasswordPolicy.check(properties.adminInitialPassword)
        users.setPassword(ADMIN, encoder.encode(properties.adminInitialPassword)!!, mustChange = true)
        events.record("auth", "ok", "admin password set from ADMIN_INITIAL_PASSWORD")
        log.info("Set {}'s initial password from ADMIN_INITIAL_PASSWORD; it must be changed at first login", ADMIN)
    }

    companion object {
        const val ADMIN = "ian"
    }
}
