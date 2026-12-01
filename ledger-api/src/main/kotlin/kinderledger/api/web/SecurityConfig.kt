package kinderledger.api.web

import kinderledger.api.auth.TokenService
import kinderledger.api.ledger.LedgerLoadState
import kinderledger.api.ledger.LedgerLoader
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity
import org.springframework.security.config.annotation.web.invoke
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.core.GrantedAuthority
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter
import org.springframework.security.web.AuthenticationEntryPoint
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.access.AccessDeniedHandler
import org.springframework.web.servlet.HandlerInterceptor
import org.springframework.web.servlet.config.annotation.InterceptorRegistry
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer
import tools.jackson.databind.json.JsonMapper
import jakarta.servlet.http.HttpServletResponse

/**
 * Access rules (plan §4.7). Roles gate actions; which children a user sees is applied in the queries.
 * A token issued while a password change is required (a first sign-in with a single-use password, D-91)
 * carries no role, so it can call only `GET /me`, `POST /auth/password` and the public endpoints.
 * Everything else, `POST /expenses` included, answers 403 `password-change-required`.
 */
@Configuration
@EnableWebSecurity
class SecurityConfig(private val json: JsonMapper) {

    @Bean
    fun securityFilterChain(http: HttpSecurity, decoder: JwtDecoder): SecurityFilterChain {
        http {
            csrf { disable() }
            httpBasic { disable() }
            formLogin { disable() }
            logout { disable() }
            sessionManagement { sessionCreationPolicy = SessionCreationPolicy.STATELESS }
            authorizeHttpRequests {
                authorize("/actuator/health/**", permitAll)
                authorize("/error", permitAll)
                authorize("/v3/api-docs/**", permitAll) // the API is bound to localhost (D-54)
                authorize(HttpMethod.POST, "/api/v1/auth/login", permitAll)
                authorize(HttpMethod.POST, "/api/v1/auth/password", authenticated)
                authorize(HttpMethod.GET, "/api/v1/me", authenticated)
                for (adminOnly in listOf("/api/v1/export.csv", "/api/v1/users/**", "/api/v1/settings/**", "/api/v1/jobs/**", "/api/v1/system/**")) {
                    authorize(adminOnly, hasRole("ADMIN"))
                }
                authorize(HttpMethod.POST, "/api/v1/expenses", hasAnyRole("ADMIN", "CONTRIBUTOR")) // D-89
                authorize(HttpMethod.GET, "/api/v1/**", hasAnyRole("ADMIN", "CONTRIBUTOR", "READ_ALL", "READ_OWN"))
                authorize("/api/v1/**", hasRole("ADMIN")) // every write (D-30)
                authorize(anyRequest, denyAll)
            }
            oauth2ResourceServer {
                jwt {
                    jwtDecoder = decoder
                    jwtAuthenticationConverter = authenticationConverter()
                }
                authenticationEntryPoint = entryPoint()
                accessDeniedHandler = accessDenied()
            }
            exceptionHandling {
                authenticationEntryPoint = entryPoint()
                accessDeniedHandler = accessDenied()
            }
        }
        return http.build()
    }

    private fun authenticationConverter() = JwtAuthenticationConverter().apply {
        setJwtGrantedAuthoritiesConverter { jwt: Jwt ->
            if (jwt.getClaimAsBoolean(TokenService.PWD_CHANGE) == true) {
                listOf<GrantedAuthority>(SimpleGrantedAuthority(PASSWORD_CHANGE_REQUIRED))
            } else {
                listOf<GrantedAuthority>(SimpleGrantedAuthority("ROLE_" + jwt.getClaimAsString(TokenService.ROLE)))
            }
        }
    }

    private fun entryPoint() = AuthenticationEntryPoint { _, response, _ ->
        write(response, HttpStatus.UNAUTHORIZED, "unauthorized", "authentication required")
    }

    private fun accessDenied() = AccessDeniedHandler { _, response, _ ->
        val pending = SecurityContextHolder.getContext().authentication?.authorities?.any { it.authority == PASSWORD_CHANGE_REQUIRED } == true
        if (pending) {
            write(response, HttpStatus.FORBIDDEN, "password-change-required", "change your password first (POST /api/v1/auth/password)")
        } else {
            write(response, HttpStatus.FORBIDDEN, "forbidden", "not allowed for your role")
        }
    }

    private fun write(response: HttpServletResponse, status: HttpStatus, code: String, detail: String) {
        response.status = status.value()
        response.contentType = "application/problem+json"
        response.writer.write(json.writeValueAsString(Problems.asMap(status, code, detail)))
    }

    companion object {
        const val PASSWORD_CHANGE_REQUIRED = "PASSWORD_CHANGE_REQUIRED"
    }
}

/** Ledger endpoints answer 503 `ledger-not-loaded` until the startup load succeeds (plan §4.1). */
@Configuration
class LedgerReadyConfig(private val loader: LedgerLoader) : WebMvcConfigurer {
    override fun addInterceptors(registry: InterceptorRegistry) {
        registry.addInterceptor(object : HandlerInterceptor {
            override fun preHandle(request: jakarta.servlet.http.HttpServletRequest, response: HttpServletResponse, handler: Any): Boolean {
                if (loader.state !is LedgerLoadState.Loaded) throw LedgerNotLoadedException()
                return true
            }
        }).addPathPatterns("/api/v1/**").excludePathPatterns("/api/v1/auth/**", "/api/v1/me", "/api/v1/users/**")
    }
}
