package kinderledger.api.web

import io.swagger.v3.oas.models.Components
import io.swagger.v3.oas.models.OpenAPI
import io.swagger.v3.oas.models.info.Info
import io.swagger.v3.oas.models.security.SecurityRequirement
import io.swagger.v3.oas.models.security.SecurityScheme
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/** The API contract for the HTMX UI and the v2 Kotlin/WASM UI (D-34), served at /v3/api-docs. */
@Configuration
class OpenApiConfig {
    @Bean
    fun openApi(): OpenAPI = OpenAPI()
        .info(
            Info().title("Kinder Ledger API").version("1.0.0-M1")
                .description("JSON API for the Kinder Ledger (D-29). Log in with POST /api/v1/auth/login and send the token as a Bearer token. Errors are RFC 9457 problems with type urn:kinder-ledger:<code>."),
        )
        .components(Components().addSecuritySchemes(BEARER, SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
        .addSecurityItem(SecurityRequirement().addList(BEARER))

    companion object {
        const val BEARER = "bearer"
    }
}
