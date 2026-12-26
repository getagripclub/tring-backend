package club.getagrip.tring.auth

import org.slf4j.LoggerFactory
import org.springframework.boot.EnvironmentPostProcessor
import org.springframework.boot.SpringApplication
import org.springframework.core.env.ConfigurableEnvironment
import org.springframework.core.env.MapPropertySource
import org.springframework.core.env.Profiles

/**
 * Turns the OpenAPI document and Scalar on only when docs were requested and both
 * admin credentials are set. Outside the local profile, a request to enable docs
 * without credentials refuses to start. Serving the spec without authentication
 * would be worse than failing the process, and silently ignoring the flag would
 * hide the misconfiguration. On the local profile the same gap only leaves docs off,
 * because that profile asks for docs by default.
 */
class ApiDocsEnvironmentPostProcessor : EnvironmentPostProcessor {
    override fun postProcessEnvironment(
        environment: ConfigurableEnvironment,
        application: SpringApplication,
    ) {
        val requested = docsRequested(environment)
        val username = environment.getProperty(USERNAME_PROPERTY).orEmpty().trim()
        val password = environment.getProperty(PASSWORD_PROPERTY).orEmpty()
        val configured = username.isNotEmpty() && password.isNotBlank()
        val local = environment.acceptsProfiles(Profiles.of("local"))
        if (requested && !configured && !local) {
            throw IllegalStateException(
                "API docs are enabled, but API_DOCS_USERNAME and API_DOCS_PASSWORD are not both set. " +
                    "Refusing to start outside the local profile so the OpenAPI document is not served " +
                    "without authentication. Set both variables, or disable API docs.",
            )
        }
        val active = requested && configured
        if (requested && !configured) {
            log.warn(
                "API docs were requested on the local profile, but API_DOCS_USERNAME or " +
                    "API_DOCS_PASSWORD is missing. Docs stay off.",
            )
        } else if (active) {
            log.info("API docs are enabled at {} for user {}", ApiDocs.PATH, username)
        }
        environment.propertySources.addFirst(
            MapPropertySource(
                "apiDocsGate",
                mapOf(
                    "springdoc.api-docs.enabled" to active.toString(),
                    "springdoc.swagger-ui.enabled" to "false",
                    "scalar.enabled" to active.toString(),
                    "scalar.path" to ApiDocs.PATH,
                    "scalar.url" to ApiDocs.SPEC,
                    "scalar.telemetry" to "false",
                    "scalar.agent.disabled" to "true",
                    "scalar.with-default-fonts" to "false",
                    "scalar.authentication.preferred-security-scheme" to BEARER_SCHEME,
                    "tring.api-docs.active" to active.toString(),
                ),
            ),
        )
    }

    private fun docsRequested(environment: ConfigurableEnvironment): Boolean =
        truthy(environment, "API_DOCS_ENABLED") ||
            truthy(environment, "springdoc.api-docs.enabled") ||
            truthy(environment, "scalar.enabled")

    private fun truthy(
        environment: ConfigurableEnvironment,
        name: String,
    ): Boolean = environment.getProperty(name, Boolean::class.java) == true

    private companion object {
        const val USERNAME_PROPERTY = "tring.api-docs.username"
        const val PASSWORD_PROPERTY = "tring.api-docs.password"
        val log = LoggerFactory.getLogger(ApiDocsEnvironmentPostProcessor::class.java)
    }
}
