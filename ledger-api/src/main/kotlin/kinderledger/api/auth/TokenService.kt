package kinderledger.api.auth

import com.nimbusds.jose.jwk.source.ImmutableSecret
import com.nimbusds.jose.proc.SecurityContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator
import org.springframework.security.oauth2.core.OAuth2Error
import org.springframework.security.oauth2.core.OAuth2TokenValidator
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult
import org.springframework.security.oauth2.jose.jws.MacAlgorithm
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.oauth2.jwt.JwsHeader
import org.springframework.security.oauth2.jwt.JwtClaimsSet
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.jwt.JwtEncoder
import org.springframework.security.oauth2.jwt.JwtEncoderParameters
import org.springframework.security.oauth2.jwt.JwtValidators
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

data class IssuedToken(val token: String, val expiresAt: Instant)

/** HS256 JWTs with `sub`, `role`, `owner` (READ_OWN only) and `pwd_change` (D-36). */
@Service
class TokenService(private val encoder: JwtEncoder, private val properties: AuthProperties) {
    /** Real time, not the ledger clock: expiry is checked against real time. */
    private val clock: Clock = Clock.systemUTC()


    fun issue(user: AppUser): IssuedToken {
        val now = clock.instant()
        val expiresAt = now.plus(properties.tokenTtl)
        val claims = JwtClaimsSet.builder()
            .issuer(ISSUER)
            .subject(user.username)
            .issuedAt(now)
            .expiresAt(expiresAt)
            .claim(ROLE, user.role.name)
            .claim(PWD_CHANGE, user.mustChangePassword)
            .claim(VERSION, user.tokenVersion)
            .apply { user.owner?.let { claim(OWNER, it.slug) } }
            .build()
        val header = JwsHeader.with(MacAlgorithm.HS256).build()
        return IssuedToken(encoder.encode(JwtEncoderParameters.from(header, claims)).tokenValue, expiresAt)
    }

    companion object {
        const val ISSUER = "kinder-ledger-api"
        const val ROLE = "role"
        const val OWNER = "owner"
        const val PWD_CHANGE = "pwd_change"
        const val VERSION = "ver"
    }
}

@Configuration
class JwtConfig {
    private fun key(properties: AuthProperties): SecretKey = SecretKeySpec(properties.jwtSecret.toByteArray(), "HmacSHA256")

    @Bean
    fun jwtEncoder(properties: AuthProperties): JwtEncoder = NimbusJwtEncoder(ImmutableSecret<SecurityContext>(key(properties)))

    @Bean
    fun jwtDecoder(properties: AuthProperties, users: UserRepository): JwtDecoder =
        NimbusJwtDecoder.withSecretKey(key(properties)).macAlgorithm(MacAlgorithm.HS256).build().apply {
            setJwtValidator(DelegatingOAuth2TokenValidator(JwtValidators.createDefaultWithIssuer(TokenService.ISSUER), CurrentUserValidator(users)))
        }
}

/**
 * R-31 / D-62: a token only works while its user exists and is enabled, and only if it carries the
 * user's current token version (bumped on every password set or change). One lookup per call.
 */
class CurrentUserValidator(private val users: UserRepository) : OAuth2TokenValidator<Jwt> {
    private val revoked = OAuth2Error("invalid_token", "this login is no longer valid; log in again", null)

    override fun validate(token: Jwt): OAuth2TokenValidatorResult {
        val user = token.subject?.let { users.find(it) }
        val version = (token.claims[TokenService.VERSION] as? Number)?.toInt()
        val valid = user != null && user.enabled && version == user.tokenVersion
        return if (valid) OAuth2TokenValidatorResult.success() else OAuth2TokenValidatorResult.failure(revoked)
    }
}
