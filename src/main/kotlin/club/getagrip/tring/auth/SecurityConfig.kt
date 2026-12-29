package club.getagrip.tring.auth

import club.getagrip.tring.holiday.AdminApiFilter
import club.getagrip.tring.holiday.AdminProperties
import club.getagrip.tring.time.StorageClock
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.annotation.Order
import org.springframework.core.env.Environment
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.invoke
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.access.intercept.AuthorizationFilter
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter
import org.springframework.web.filter.OncePerRequestFilter

const val BEARER_SCHEME = "bearer"

@Configuration
class SecurityConfig {
    @Bean
    fun passwordEncoder(): PasswordEncoder = BCryptPasswordEncoder()

    @Bean
    fun accessTokens(
        environment: Environment,
        properties: AuthProperties,
        clock: StorageClock,
    ): AccessTokens {
        requirePositiveTtl(properties.accessTtl, "JWT_ACCESS_TTL")
        requirePositiveTtl(properties.refreshTtl, "JWT_REFRESH_TTL")
        return AccessTokens(
            JwtSigningKeys.resolve(environment, properties.jwtSecret),
            properties.accessTtl,
            clock.asClock(),
        )
    }

    @Bean
    @Order(2)
    fun adminSecurityFilterChain(
        http: HttpSecurity,
        properties: AdminProperties,
    ): SecurityFilterChain {
        // Spring Security matches the application-relative path and authenticates admin credentials
        // in its own chain; a user JWT cannot grant administrative access.
        http.securityMatcher("/admin", "/admin/**")
        http {
            csrf { disable() }
            logout { disable() }
            sessionManagement { sessionCreationPolicy = SessionCreationPolicy.STATELESS }
            authorizeHttpRequests { authorize(anyRequest, hasRole("ADMIN")) }
            exceptionHandling {
                authenticationEntryPoint = JsonSecurityErrors.unauthorized
                accessDeniedHandler = JsonSecurityErrors.forbidden
            }
            addFilterBefore<AuthorizationFilter>(AdminApiFilter(properties))
        }
        return http.build()
    }

    @Bean
    @Order(3)
    fun securityFilterChain(
        http: HttpSecurity,
        authService: AuthService,
        apiDocs: ApiDocsCredentials,
    ): SecurityFilterChain {
        val filter = AccessTokenFilter(authService)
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
                authenticationEntryPoint = JsonSecurityErrors.unauthorized
                accessDeniedHandler = JsonSecurityErrors.forbidden
            }
            authorizeHttpRequests {
                authorize("/error", permitAll)
                authorize("/ping", permitAll)
                authorize("/actuator/health", permitAll)
                authorize("/actuator/health/**", permitAll)
                authorize("/holidays", permitAll)
                authorize("/holidays/**", permitAll)
                authorize("/auth/**", permitAll)
                if (!apiDocs.active) {
                    for (pattern in ApiDocs.securityMatchers) {
                        authorize(pattern, permitAll)
                    }
                }
                authorize("/swagger-ui.html", permitAll)
                authorize("/swagger-ui/**", permitAll)
                authorize(anyRequest, authenticated)
            }
            addFilterBefore<UsernamePasswordAuthenticationFilter>(filter)
        }
        return http.build()
    }
}

private class AccessTokenFilter(
    private val authService: AuthService,
) : OncePerRequestFilter() {
    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        val bearer = bearerToken(request.getHeader("Authorization"))
        if (bearer != null) {
            val identity = authService.authenticateIdentity(bearer)
            if (identity != null) {
                val authentication =
                    UsernamePasswordAuthenticationToken(
                        identity.userId,
                        null,
                        listOf(SimpleGrantedAuthority("ROLE_USER")),
                    ).also { it.details = identity.sessionId }
                val context = SecurityContextHolder.createEmptyContext()
                context.authentication = authentication
                SecurityContextHolder.setContext(context)
            }
        }
        filterChain.doFilter(request, response)
    }

    private fun bearerToken(header: String?): String? {
        if (header.isNullOrBlank()) {
            return null
        }
        val parts = header.trim().split(' ', limit = 2)
        if (parts.size != 2 || !parts[0].equals("Bearer", ignoreCase = true)) {
            return null
        }
        val token = parts[1].trim()
        if (token.isEmpty() || token.length > MAX_BEARER_LENGTH) {
            return null
        }
        return token
    }

    private companion object {
        const val MAX_BEARER_LENGTH = 4096
    }
}
