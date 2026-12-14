package club.getagrip.dday.auth

import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpHeaders
import java.net.URI

internal class WebSessionOrigin(
    configured: String,
) {
    private val origin = configured.takeIf(String::isNotEmpty)?.also(::validate)

    val enabled: Boolean
        get() = origin != null

    fun matches(request: HttpServletRequest): Boolean =
        origin != null && request.getHeaders(HttpHeaders.ORIGIN).toList().singleOrNull() == origin

    private fun validate(value: String) {
        val uri = runCatching { URI(value) }.getOrNull()
        val host = uri?.host
        require(
            uri != null && uri.scheme == "https" && host != null && host == host.lowercase() &&
                (uri.port == -1 || (uri.port in 1..65535 && uri.port != 443)) &&
                value == if (uri.port == -1) "https://$host" else "https://$host:${uri.port}",
        ) { "WEB_AUTH_ORIGIN must be a canonical HTTPS origin" }
    }
}
