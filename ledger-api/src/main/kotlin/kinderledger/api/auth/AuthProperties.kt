package kinderledger.api.auth

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration
import java.time.Instant

/** `ledger.auth.*` (D-36, D-37). The API refuses to start without a JWT secret of at least 32 bytes. */
@ConfigurationProperties("ledger.auth")
data class AuthProperties(
    val jwtSecret: String = "",
    val tokenTtl: Duration = Duration.ofHours(8),
    /** ian's password while ian has none: on the first start and after a restore (D-58). */
    val adminInitialPassword: String = "",
    val bcryptCost: Int = 12,
    /** How long a single-use password stays valid after ian issues it (D-91). */
    val singleUsePasswordDays: Long = 7,
) {
    init {
        require(jwtSecret.toByteArray().size >= 32) { "ledger.auth.jwt-secret (JWT_SECRET) must be at least 32 bytes" }
        require(singleUsePasswordDays in 1..365) { "ledger.auth.single-use-password-days (SINGLE_USE_PASSWORD_DAYS) must be 1 to 365" }
    }

    fun singleUseExpiry(issuedAt: Instant): Instant = issuedAt.plus(Duration.ofDays(singleUsePasswordDays))
}
