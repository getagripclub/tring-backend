package club.getagrip.dday.holiday.config

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

@ConfigurationProperties(prefix = "dday.admin")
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

@Component
class AdminApiFilter(
    private val properties: AdminProperties,
) : OncePerRequestFilter() {
    override fun shouldNotFilter(request: HttpServletRequest): Boolean = !request.requestURI.startsWith("/admin/")

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        val expected = properties.token.trim()
        if (expected.isEmpty()) {
            write(response, HttpServletResponse.SC_NOT_FOUND, "Admin API is disabled")
            return
        }
        val presented = AdminTokens.bearerToken(request.getHeader("Authorization"))
        if (!AdminTokens.matches(expected, presented)) {
            write(response, HttpServletResponse.SC_UNAUTHORIZED, "Admin token is missing or invalid")
            return
        }
        filterChain.doFilter(request, response)
    }

    private fun write(
        response: HttpServletResponse,
        status: Int,
        message: String,
    ) {
        response.status = status
        response.characterEncoding = StandardCharsets.UTF_8.name()
        response.contentType = "application/json"
        response.writer.write("""{"error":"$message"}""")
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
