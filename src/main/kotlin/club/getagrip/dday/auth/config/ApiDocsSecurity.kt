package club.getagrip.dday.auth.config

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.annotation.Order
import org.springframework.http.HttpHeaders
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.invoke
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.web.AuthenticationEntryPoint
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.access.intercept.AuthorizationFilter
import org.springframework.web.filter.OncePerRequestFilter
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64

object ApiDocs {
    const val PATH = "/docs"
    const val SPEC = "/v3/api-docs"
    const val REALM = "API docs"

    val securityMatchers: Array<String> =
        arrayOf(
            PATH,
            "$PATH/**",
            SPEC,
            "$SPEC.yaml",
            "$SPEC/**",
        )
}

@ConfigurationProperties(prefix = "dday.api-docs")
class ApiDocsProperties {
    var username: String = ""
    var password: String = ""
    var active: Boolean = false
}

class ApiDocsCredentials(
    val active: Boolean,
    val username: String,
    private val passwordHash: String,
    private val passwordEncoder: PasswordEncoder,
) {
    fun matches(
        presentedUsername: String,
        presentedPassword: String,
    ): Boolean {
        val userMatches = constantTimeEquals(username, presentedUsername)
        val passwordMatches = passwordEncoder.matches(presentedPassword, passwordHash)
        return userMatches && passwordMatches
    }

    override fun toString(): String = "ApiDocsCredentials(active=$active)"

    private companion object {
        fun constantTimeEquals(
            expected: String,
            presented: String,
        ): Boolean {
            val digest = MessageDigest.getInstance("SHA-256")
            val expectedHash = digest.digest(expected.toByteArray(StandardCharsets.UTF_8))
            val presentedHash = digest.digest(presented.toByteArray(StandardCharsets.UTF_8))
            return MessageDigest.isEqual(expectedHash, presentedHash)
        }
    }
}

@Configuration
class ApiDocsSecurityConfig {
    @Bean
    fun apiDocsCredentials(
        properties: ApiDocsProperties,
        passwordEncoder: PasswordEncoder,
    ): ApiDocsCredentials {
        val username = properties.username.trim()
        val password = properties.password
        properties.password = ""
        if (properties.active && (username.isEmpty() || password.isBlank())) {
            throw IllegalStateException(
                "API docs are marked active but API_DOCS_USERNAME or API_DOCS_PASSWORD is missing",
            )
        }
        if (properties.active && password.toByteArray(StandardCharsets.UTF_8).size > BCRYPT_MAX_BYTES) {
            throw IllegalStateException(
                "API_DOCS_PASSWORD must be at most $BCRYPT_MAX_BYTES bytes so it can be stored with BCrypt",
            )
        }
        val hash =
            if (properties.active) {
                passwordEncoder.encode(password)
                    ?: throw IllegalStateException("API_DOCS_PASSWORD could not be encoded")
            } else {
                ""
            }
        return ApiDocsCredentials(properties.active, username, hash, passwordEncoder)
    }

    @Bean
    @Order(1)
    @ConditionalOnProperty(prefix = "dday.api-docs", name = ["active"], havingValue = "true")
    fun apiDocsSecurityFilterChain(
        http: HttpSecurity,
        credentials: ApiDocsCredentials,
    ): SecurityFilterChain {
        val entryPoint = ApiDocsEntryPoint()
        http.securityMatcher(*ApiDocs.securityMatchers)
        http {
            csrf { disable() }
            logout { disable() }
            sessionManagement {
                sessionCreationPolicy = SessionCreationPolicy.STATELESS
            }
            securityContext {
                requireExplicitSave = false
            }
            exceptionHandling {
                authenticationEntryPoint = entryPoint
                accessDeniedHandler = JsonSecurityErrors.forbidden
            }
            authorizeHttpRequests {
                authorize(anyRequest, authenticated)
            }
            addFilterBefore<AuthorizationFilter>(ApiDocsBasicFilter(credentials))
        }
        return http.build()
    }

    private companion object {
        const val BCRYPT_MAX_BYTES = 72
    }
}

private class ApiDocsBasicFilter(
    private val credentials: ApiDocsCredentials,
) : OncePerRequestFilter() {
    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        val presented = basicCredentials(request.getHeader(HttpHeaders.AUTHORIZATION))
        if (presented != null && credentials.matches(presented.first, presented.second)) {
            val authentication =
                UsernamePasswordAuthenticationToken(
                    credentials.username,
                    null,
                    listOf(SimpleGrantedAuthority("ROLE_API_DOCS")),
                )
            val context = SecurityContextHolder.createEmptyContext()
            context.authentication = authentication
            SecurityContextHolder.setContext(context)
        }
        filterChain.doFilter(request, response)
    }

    private fun basicCredentials(header: String?): Pair<String, String>? {
        if (header.isNullOrBlank()) {
            return null
        }
        val parts = header.trim().split(' ', limit = 2)
        if (parts.size != 2 || !parts[0].equals("Basic", ignoreCase = true)) {
            return null
        }
        if (parts[1].length > MAX_BASIC_TOKEN_LENGTH) {
            return "" to ""
        }
        val decoded =
            try {
                String(Base64.getDecoder().decode(parts[1].trim()), StandardCharsets.UTF_8)
            } catch (_: IllegalArgumentException) {
                return "" to ""
            }
        val separator = decoded.indexOf(':')
        if (separator < 0) {
            return decoded to ""
        }
        return decoded.substring(0, separator) to decoded.substring(separator + 1)
    }

    private companion object {
        const val MAX_BASIC_TOKEN_LENGTH = 1024
    }
}

private class ApiDocsEntryPoint : AuthenticationEntryPoint {
    override fun commence(
        request: HttpServletRequest,
        response: HttpServletResponse,
        authException: org.springframework.security.core.AuthenticationException,
    ) {
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, """Basic realm="${ApiDocs.REALM}", charset="UTF-8"""")
        JsonSecurityErrors.unauthorized.commence(request, response, authException)
    }
}
