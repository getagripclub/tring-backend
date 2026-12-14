package club.getagrip.dday.auth

import club.getagrip.dday.time.TimeProperties
import club.getagrip.dday.time.formatApiInstant
import io.swagger.v3.oas.models.Components
import io.swagger.v3.oas.models.OpenAPI
import io.swagger.v3.oas.models.info.Info
import io.swagger.v3.oas.models.media.Schema
import io.swagger.v3.oas.models.security.SecurityScheme
import org.springdoc.core.customizers.OpenApiCustomizer
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Instant

@Configuration
class OpenApiConfig {
    @Bean
    fun authOpenApiCustomizer(time: TimeProperties): OpenApiCustomizer =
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
            components.addSecuritySchemes(
                WEB_SESSION_SCHEME,
                SecurityScheme()
                    .type(SecurityScheme.Type.APIKEY)
                    .`in`(SecurityScheme.In.COOKIE)
                    .name(WEB_SESSION_COOKIE)
                    .description("Same-origin WebView cookie when WEB_AUTH_ORIGIN is configured. Writes also require that Origin."),
            )
            openApi.components(components)
            val sample = formatApiInstant(SAMPLE_INSTANT, time.displayZone)
            describeTimeFields(openApi, sample, time.displayZone.id)
            openApi.info(
                Info()
                    .title("dday")
                    .version("0.0.1")
                    .description(
                        "D-Day countdown API. Sign in with Google, Naver, Kakao, or Apple via POST /auth/oauth/{provider}. " +
                            "Personal D-Days, monthly schedules, and the current user accept an access JWT " +
                            "or a same-origin WebView session when configured. " +
                            "Admin routes use ADMIN_API_TOKEN. " +
                            "Instants are stored in ${time.storageZone.id} and returned as ISO-8601 in " +
                            "${time.displayZone.id}, for example $sample. " +
                            "A request instant may use an offset or Z, which is converted to UTC. " +
                            "A request instant with no offset is read as ${time.displayZone.id}. " +
                            "Date-only fields are Korean calendar dates and are not instants. " +
                            "D-Day days counts calendar days from today in ${time.displayZone.id}.",
                    ),
            )
        }

    private fun describeTimeFields(
        openApi: OpenAPI,
        instantExample: String,
        displayZone: String,
    ) {
        val schemas = openApi.components?.schemas ?: return
        for (schema in schemas.values) {
            annotate(schema, instantExample, displayZone)
        }
    }

    private fun annotate(
        schema: Schema<*>,
        instantExample: String,
        displayZone: String,
    ) {
        val properties = schema.properties ?: return
        for (property in properties.values) {
            when (property.format) {
                "date-time" -> {
                    property.example = instantExample
                    property.description = merge(property.description, instantRule(instantExample, displayZone))
                }

                "date" -> {
                    property.description = merge(property.description, DATE_RULE)
                }
            }
        }
    }

    private fun merge(
        existing: String?,
        rule: String,
    ): String {
        if (existing.isNullOrBlank()) {
            return rule
        }
        if (existing.contains("Asia/Seoul") || existing.contains("ISO-8601") || existing.contains("yyyy-MM-dd")) {
            return existing
        }
        return "$existing $rule"
    }

    private fun instantRule(
        example: String,
        displayZone: String,
    ): String =
        "ISO-8601 instant in $displayZone (for example $example). " +
            "On input, an offset or Z is converted to UTC. A value with no offset is read as $displayZone."

    private companion object {
        val SAMPLE_INSTANT: Instant = Instant.parse("2026-11-29T23:55:00Z")
        const val DATE_RULE =
            "Korean calendar date (Asia/Seoul), yyyy-MM-dd. It is not an instant and has no offset."
    }
}
