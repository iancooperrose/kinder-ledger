package kinderledger.api.auth

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/** `ledger.auth.*` (D-36, D-37). The API refuses to start without a JWT secret of at least 32 bytes. */
@ConfigurationProperties("ledger.auth")
data class AuthProperties(
    val jwtSecret: String = "",
    val tokenTtl: Duration = Duration.ofHours(8),
    /** ian's password while ian has none: on the first start and after a restore (D-58). */
    val adminInitialPassword: String = "",
    val bcryptCost: Int = 12,
) {
    init {
        require(jwtSecret.toByteArray().size >= 32) { "ledger.auth.jwt-secret (JWT_SECRET) must be at least 32 bytes" }
    }
}
