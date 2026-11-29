package club.getagrip.dday.auth

import io.swagger.v3.oas.models.Components
import io.swagger.v3.oas.models.info.Info
import io.swagger.v3.oas.models.security.SecurityScheme
import org.springdoc.core.customizers.OpenApiCustomizer
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration
class OpenApiConfig {
    @Bean
    fun authOpenApiCustomizer(): OpenApiCustomizer =
        OpenApiCustomizer { openApi ->
            val components = openApi.components ?: Components()
            components.addSecuritySchemes(
                BEARER_SCHEME,
                SecurityScheme()
                    .type(SecurityScheme.Type.HTTP)
                    .scheme("bearer")
                    .bearerFormat("JWT")
                    .description(
                        "User access JWT from POST /auth/oauth/{provider}. " +
                            "Admin routes use the same header with ADMIN_API_TOKEN.",
                    ),
            )
            openApi.components(components)
            openApi.info(
                Info()
                    .title("dday")
                    .version("0.0.1")
                    .description(
                        "D-Day countdown API. Sign in with Google, Naver, Kakao, or Apple via POST /auth/oauth/{provider}. " +
                            "Personal D-Days, monthly schedules, and the current user use an access JWT. " +
                            "Admin routes use ADMIN_API_TOKEN.",
                    ),
            )
        }
}
