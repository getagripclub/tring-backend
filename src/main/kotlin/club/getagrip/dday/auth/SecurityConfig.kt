package club.getagrip.dday.auth

import club.getagrip.dday.time.StorageClock
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.annotation.Order
import org.springframework.core.env.Environment
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.invoke
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher
import org.springframework.security.web.util.matcher.OrRequestMatcher
import org.springframework.web.filter.OncePerRequestFilter
import java.util.UUID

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
    fun securityFilterChain(
        http: HttpSecurity,
        accessTokens: AccessTokens,
        apiDocs: ApiDocsCredentials,
        authProperties: AuthProperties,
        webSessions: WebSessionService,
    ): SecurityFilterChain {
        val filter = AccessTokenFilter(accessTokens, webSessions, WebSessionOrigin(authProperties.webOrigin))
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
                authorize("/admin/**", permitAll)
                authorize(WEB_HANDOFF_PATH, authenticated)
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
    private val accessTokens: AccessTokens,
    private val webSessions: WebSessionService,
    private val webOrigin: WebSessionOrigin,
) : OncePerRequestFilter() {
    private val paths = PathPatternRequestMatcher.withDefaults()
    private val handoff = paths.matcher(WEB_HANDOFF_PATH)
    private val browserSession = paths.matcher(WEB_SESSION_PATH)
    private val ddayResource = OrRequestMatcher(paths.matcher("/ddays"), paths.matcher("/ddays/{id}"))
    private val personalReadResource = OrRequestMatcher(paths.matcher("/users/me"), paths.matcher("/schedules"))

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        val isBrowserSession = browserSession.matches(request)
        if (isBrowserSession || handoff.matches(request)) {
            response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store")
            if (!webOrigin.enabled) {
                JsonSecurityErrors.write(response, HttpStatus.NOT_FOUND, "Not Found")
                return
            }
            if (isBrowserSession && request.method in SESSION_MUTATIONS && !webOrigin.matches(request)) {
                JsonSecurityErrors.write(response, HttpStatus.FORBIDDEN, JsonSecurityErrors.FORBIDDEN)
                return
            }
        }

        val authorization = request.getHeaders(HttpHeaders.AUTHORIZATION).toList()
        if (authorization.isNotEmpty()) {
            val userId = bearerToken(authorization.singleOrNull())?.let(accessTokens::verify)
            if (userId != null) authenticate(userId)
        } else if (webOrigin.enabled && acceptsWebSession(request)) {
            val userId = request.webSessionCookie()?.let(webSessions::sessionUser)
            if (userId != null) {
                response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store")
                if (request.method !in READ_METHODS && !webOrigin.matches(request)) {
                    JsonSecurityErrors.write(response, HttpStatus.FORBIDDEN, JsonSecurityErrors.FORBIDDEN)
                    return
                }
                authenticate(userId)
            }
        }
        filterChain.doFilter(request, response)
    }

    private fun acceptsWebSession(request: HttpServletRequest): Boolean {
        val method = request.method
        return if (method in READ_METHODS) {
            ddayResource.matches(request) || personalReadResource.matches(request)
        } else {
            method in DDAY_MUTATIONS && ddayResource.matches(request)
        }
    }

    private fun authenticate(userId: UUID) {
        val context = SecurityContextHolder.createEmptyContext()
        context.authentication =
            UsernamePasswordAuthenticationToken(userId, null, listOf(SimpleGrantedAuthority("ROLE_USER")))
        SecurityContextHolder.setContext(context)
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
        val READ_METHODS = setOf(HttpMethod.GET.name(), HttpMethod.HEAD.name())
        val SESSION_MUTATIONS = setOf(HttpMethod.POST.name(), HttpMethod.DELETE.name())
        val DDAY_MUTATIONS = setOf(HttpMethod.POST.name(), HttpMethod.PUT.name(), HttpMethod.PATCH.name(), HttpMethod.DELETE.name())
    }
}
