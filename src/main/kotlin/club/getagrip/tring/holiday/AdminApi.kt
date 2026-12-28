package club.getagrip.tring.holiday

import club.getagrip.tring.error.ApiError
import club.getagrip.tring.error.writeApiError
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.http.HttpStatus
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

@ConfigurationProperties(prefix = "tring.admin")
class AdminProperties {
    var token: String = ""

    fun enabled(): Boolean = token.trim().isNotEmpty()
}

object AdminTokens {
    fun matches(
        expected: String,
        presented: String?,
    ): Boolean {
        val actual = presented ?: ""
        val expectedHash = sha256(expected)
        val actualHash = sha256(actual)
        return MessageDigest.isEqual(expectedHash, actualHash)
    }

    fun bearerToken(authorization: String?): String? {
        if (authorization.isNullOrBlank()) {
            return null
        }
        val parts = authorization.trim().split(" ", limit = 2)
        if (parts.size != 2 || !parts[0].equals("Bearer", ignoreCase = true)) {
            return null
        }
        return parts[1].trim().ifEmpty { null }
    }

    private fun sha256(value: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(StandardCharsets.UTF_8))
}

internal class AdminApiFilter(
    private val properties: AdminProperties,
) : OncePerRequestFilter() {
    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        val expected = properties.token.trim()
        if (expected.isEmpty()) {
            response.writeApiError(HttpStatus.NOT_FOUND, ApiError("NOT_FOUND", "Admin API is disabled"))
            return
        }
        val presented = AdminTokens.bearerToken(request.getHeader("Authorization"))
        if (!AdminTokens.matches(expected, presented)) {
            response.writeApiError(HttpStatus.UNAUTHORIZED, ApiError("AUTHENTICATION_REQUIRED", "Admin token is missing or invalid"))
            return
        }
        val context = SecurityContextHolder.createEmptyContext()
        context.authentication = UsernamePasswordAuthenticationToken("admin-api", null, listOf(SimpleGrantedAuthority("ROLE_ADMIN")))
        SecurityContextHolder.setContext(context)
        filterChain.doFilter(request, response)
    }
}

@Component
class AdminApiAvailability(
    private val properties: AdminProperties,
) : ApplicationRunner {
    override fun run(args: ApplicationArguments) {
        if (!properties.enabled()) {
            log.warn("ADMIN_API_TOKEN is not set; admin holiday sync is disabled")
        }
    }

    private companion object {
        val log = LoggerFactory.getLogger(AdminApiAvailability::class.java)
    }
}
