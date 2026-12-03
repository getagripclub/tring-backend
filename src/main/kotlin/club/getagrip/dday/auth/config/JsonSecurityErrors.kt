package club.getagrip.dday.auth.config

import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.security.web.AuthenticationEntryPoint
import org.springframework.security.web.access.AccessDeniedHandler
import java.nio.charset.StandardCharsets

object JsonSecurityErrors {
    const val AUTH_REQUIRED = "Authentication is required"
    const val FORBIDDEN = "Forbidden"

    val unauthorized: AuthenticationEntryPoint =
        AuthenticationEntryPoint { _, response, _ ->
            write(response, HttpStatus.UNAUTHORIZED, AUTH_REQUIRED)
        }

    val forbidden: AccessDeniedHandler =
        AccessDeniedHandler { _, response, _ ->
            write(response, HttpStatus.FORBIDDEN, FORBIDDEN)
        }

    private fun write(
        response: HttpServletResponse,
        status: HttpStatus,
        message: String,
    ) {
        response.status = status.value()
        response.characterEncoding = StandardCharsets.UTF_8.name()
        response.contentType = MediaType.APPLICATION_JSON_VALUE
        response.writer.write("""{"error":"$message"}""")
    }
}
