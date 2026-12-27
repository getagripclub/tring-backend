package club.getagrip.tring.error

import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import tools.jackson.databind.json.JsonMapper
import java.nio.charset.StandardCharsets

data class ApiError(
    val code: String,
    val message: String,
) {
    // Compatibility with already released clients.
    val error: String = message
}

// Servlet filters run before MVC advice. Use the same error model there.
private val errorMapper = JsonMapper.builder().build()

internal fun HttpServletResponse.writeApiError(
    status: HttpStatus,
    error: ApiError,
) {
    this.status = status.value()
    characterEncoding = StandardCharsets.UTF_8.name()
    contentType = MediaType.APPLICATION_JSON_VALUE
    writer.write(errorMapper.writeValueAsString(error))
}
