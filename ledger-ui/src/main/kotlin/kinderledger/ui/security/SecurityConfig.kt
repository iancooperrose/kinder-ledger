package kinderledger.ui.security

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import kinderledger.ui.api.ApiException
import kinderledger.ui.api.LedgerApiClient
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpMethod
import org.springframework.security.authentication.AuthenticationProvider
import org.springframework.security.authentication.AuthenticationServiceException
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.invoke
import org.springframework.security.core.Authentication
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.web.AuthenticationEntryPoint
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.access.intercept.AuthorizationFilter
import org.springframework.security.web.authentication.ExceptionMappingAuthenticationFailureHandler
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint
import org.springframework.security.web.context.HttpSessionSecurityContextRepository
import org.springframework.security.web.context.SecurityContextRepository
import org.springframework.web.client.ResourceAccessException
import org.springframework.web.filter.OncePerRequestFilter

/** HTMX requests can't follow a redirect to a full page; `HX-Redirect` makes the browser do it. */
fun HttpServletRequest.isHtmx() = getHeader("HX-Request") == "true"

fun HttpServletResponse.redirectTo(request: HttpServletRequest, path: String, htmxStatus: Int = HttpServletResponse.SC_OK) {
    if (request.isHtmx()) {
        status = htmxStatus
        setHeader("HX-Redirect", request.contextPath + path)
    } else {
        sendRedirect(request.contextPath + path)
    }
}

@Configuration
class SecurityConfig {

    @Bean
    fun securityContextRepository(): SecurityContextRepository = HttpSessionSecurityContextRepository()

    /** Form login, checked by the API: `POST /auth/login` (D-36). */
    @Bean
    fun apiAuthenticationProvider(api: LedgerApiClient) = object : AuthenticationProvider {
        override fun authenticate(authentication: Authentication): Authentication {
            val response = try {
                api.login(authentication.name, authentication.credentials?.toString().orEmpty())
            } catch (e: ApiException) {
                if (e.status == 401) throw BadCredentialsException("sign-in failed")
                throw AuthenticationServiceException("the ledger service is unavailable", e)
            } catch (e: ResourceAccessException) {
                throw AuthenticationServiceException("the ledger service is unavailable", e)
            }
            return SessionUser.of(response).toAuthentication()
        }

        override fun supports(authentication: Class<*>) = UsernamePasswordAuthenticationToken::class.java.isAssignableFrom(authentication)
    }

    @Bean
    fun filterChain(http: HttpSecurity, contextRepository: SecurityContextRepository): SecurityFilterChain {
        http {
            securityContext { securityContextRepository = contextRepository }
            authorizeHttpRequests {
                authorize("/login", permitAll)
                authorize("/webjars/**", permitAll)
                authorize("/css/**", permitAll)
                authorize("/actuator/health/**", permitAll)
                authorize("/actuator/health", permitAll)
                authorize("/error", permitAll)
                // Admin-only pages and every write (plan §4.7); the API enforces the same rules.
                authorize("/admin/**", hasRole(SessionUser.ADMIN))
                authorize("/transactions/new", hasRole(SessionUser.ADMIN))
                authorize("/expenses/**", hasAnyRole(SessionUser.ADMIN, SessionUser.CONTRIBUTOR))
                authorize("/export", hasRole(SessionUser.ADMIN))
                authorize("/export.csv", hasRole(SessionUser.ADMIN))
                authorize(HttpMethod.POST, "/transactions/**", hasRole(SessionUser.ADMIN))
                authorize(HttpMethod.POST, "/withholding/**", hasRole(SessionUser.ADMIN))
                authorize(anyRequest, authenticated)
            }
            formLogin {
                loginPage = "/login"
                authenticationFailureHandler = ExceptionMappingAuthenticationFailureHandler().apply {
                    setDefaultFailureUrl("/login?error")
                    setExceptionMappings(mapOf(AuthenticationServiceException::class.java.name to "/login?unavailable"))
                }
            }
            logout {
                logoutUrl = "/logout"
                logoutSuccessUrl = "/login?logout"
            }
            exceptionHandling {
                authenticationEntryPoint = htmxAwareEntryPoint()
                accessDeniedPage = "/forbidden"
            }
            addFilterBefore<AuthorizationFilter>(PasswordChangeFilter())
        }
        return http.build()
    }

    private fun htmxAwareEntryPoint(): AuthenticationEntryPoint {
        val page = LoginUrlAuthenticationEntryPoint("/login")
        return AuthenticationEntryPoint { request, response, e ->
            if (request.isHtmx()) response.redirectTo(request, "/login", HttpServletResponse.SC_UNAUTHORIZED) else page.commence(request, response, e)
        }
    }
}

/** While a password change is required, every page sends the user to `/password` (plan §6, D-37). */
class PasswordChangeFilter : OncePerRequestFilter() {
    private val open = listOf("/password", "/logout", "/login", "/webjars/", "/css/", "/actuator/", "/error")

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        val user = SecurityContextHolder.getContext().authentication?.principal as? SessionUser
        val path = request.requestURI.removePrefix(request.contextPath)
        if (user != null && user.mustChangePassword && open.none { path.startsWith(it) }) {
            response.redirectTo(request, "/password")
            return
        }
        chain.doFilter(request, response)
    }
}
