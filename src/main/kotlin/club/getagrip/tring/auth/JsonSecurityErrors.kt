package club.getagrip.tring.auth

import club.getagrip.tring.error.ApiError
import club.getagrip.tring.error.writeApiError
import org.springframework.http.HttpStatus
import org.springframework.security.web.AuthenticationEntryPoint
import org.springframework.security.web.access.AccessDeniedHandler

object JsonSecurityErrors {
    const val FORBIDDEN = "Forbidden"

    val unauthorized: AuthenticationEntryPoint =
        AuthenticationEntryPoint { _, response, _ ->
            response.writeApiError(
                HttpStatus.UNAUTHORIZED,
                ApiError(AuthenticationRequiredException.CODE, AuthenticationRequiredException.MESSAGE),
            )
        }

    val forbidden: AccessDeniedHandler =
        AccessDeniedHandler { _, response, _ ->
            response.writeApiError(HttpStatus.FORBIDDEN, ApiError("FORBIDDEN", FORBIDDEN))
        }
}
