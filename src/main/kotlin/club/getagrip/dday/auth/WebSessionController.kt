package club.getagrip.dday.auth

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseCookie
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import java.time.Duration
import java.util.UUID

internal const val WEB_HANDOFF_PATH = "/auth/web/handoffs"
internal const val WEB_SESSION_PATH = "/auth/web/session"
internal const val WEB_SESSION_COOKIE = "__Host-tring-session"
internal const val WEB_SESSION_SCHEME = "webSession"

data class WebHandoffRequest(
    val challenge: String,
)

data class WebHandoffResponse(
    val code: String,
)

data class WebSessionRequest(
    val code: String,
    val verifier: String,
)

@RestController
@Tag(name = "Auth")
class WebSessionController(
    private val sessions: WebSessionService,
) {
    @PostMapping(WEB_HANDOFF_PATH)
    @Operation(summary = "Issue a one-time WebView handoff for this native user")
    @ApiResponse(responseCode = "201", description = "Issued a one-time handoff code", useReturnTypeSchema = true)
    @SecurityRequirement(name = BEARER_SCHEME)
    fun handoff(
        @AuthenticationPrincipal userId: UUID,
        @RequestBody body: WebHandoffRequest,
    ): ResponseEntity<WebHandoffResponse> =
        ResponseEntity
            .status(HttpStatus.CREATED)
            .body(WebHandoffResponse(sessions.issueHandoff(userId, body.challenge)))

    @PostMapping(WEB_SESSION_PATH)
    @Operation(summary = "Exchange the one-time handoff for a WebView browser session")
    @ApiResponse(responseCode = "204", description = "Established the WebView session with a Set-Cookie header")
    fun exchange(
        @RequestBody body: WebSessionRequest,
        request: HttpServletRequest,
    ): ResponseEntity<Void> {
        val session = sessions.exchangeHandoff(body.code, body.verifier, request.webSessionCookie())
        return sessionResponse(session, WebSessionService.SESSION_TTL)
    }

    @DeleteMapping(WEB_SESSION_PATH)
    @Operation(summary = "End this browser's WebView session")
    @ApiResponse(responseCode = "204", description = "Cleared the WebView session cookie")
    fun logout(request: HttpServletRequest): ResponseEntity<Void> {
        sessions.logout(request.webSessionCookie())
        return sessionResponse("", Duration.ZERO)
    }

    private fun sessionResponse(
        value: String,
        maxAge: Duration,
    ): ResponseEntity<Void> {
        val cookie =
            ResponseCookie
                .from(WEB_SESSION_COOKIE, value)
                .httpOnly(true)
                .secure(true)
                .sameSite("Strict")
                .path("/")
                .maxAge(maxAge)
                .build()
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, cookie.toString()).build()
    }
}

internal fun HttpServletRequest.webSessionCookie(): String? = cookies?.singleOrNull { it.name == WEB_SESSION_COOKIE }?.value
