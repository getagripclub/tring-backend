package club.getagrip.tring.auth

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.headers.Header
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/auth")
@Tag(name = "Auth")
class AuthController(
    private val authService: AuthService,
) {
    @PostMapping("/oauth/{provider}")
    @Operation(
        summary = "Exchange a provider token for a session",
        description =
            "provider is google, naver, kakao, or apple. " +
                "Google and Apple: token is an id_token. The signature is checked against the provider JWKS, " +
                "and iss, aud (a configured client id), and exp are checked. " +
                "Kakao: token is an access_token verified against the configured app ID, member ID, expiry, and user profile. " +
                "Naver: token is an access_token for https://openapi.naver.com/v1/nid/me. " +
                "The user is found or created by the provider and provider user id. " +
                "Apple may send nonce and name. name is stored as the nickname only on the first login. " +
                "A provider with no configured client ids responds 503.",
    )
    @ApiResponses(
        value = [
            ApiResponse(responseCode = "200", description = "Session started. A new user is created on the first login."),
            ApiResponse(responseCode = "400", description = "Unsupported provider or invalid body."),
            ApiResponse(responseCode = "401", description = "Provider token is invalid."),
            ApiResponse(responseCode = "409", description = "Concurrent registration already succeeded; sign in again."),
            ApiResponse(
                responseCode = "503",
                description = "Provider is not configured, or the provider could not be reached.",
            ),
        ],
    )
    fun oauth(
        @Parameter(
            description = "OAuth provider. One of google, naver, kakao, or apple. Matching is case-insensitive.",
            schema = Schema(allowableValues = ["google", "naver", "kakao", "apple"]),
        )
        @PathVariable provider: String,
        @Valid @RequestBody request: OAuthLoginRequest,
    ): TokenResponse {
        val resolved =
            OAuthProvider.fromPath(provider)
                ?: throw UnsupportedOAuthProviderException()
        return authService.loginWithProvider(resolved, request)
    }

    @PostMapping("/refresh")
    @Operation(summary = "Rotate the refresh token and issue a new access token")
    @ApiResponses(
        value = [
            ApiResponse(responseCode = "200", description = "New access and refresh tokens."),
            ApiResponse(responseCode = "400", description = "Missing or malformed request body."),
            ApiResponse(responseCode = "401", description = "Refresh token is unknown, expired, or revoked."),
        ],
    )
    fun refresh(
        @Valid @RequestBody request: RefreshTokenRequest,
    ): TokenResponse = authService.refresh(request.refreshToken)

    @PostMapping("/logout")
    @Operation(summary = "Revoke the presented login session")
    fun logout(
        @Valid @RequestBody request: RefreshTokenRequest,
    ): ResponseEntity<Void> {
        authService.logout(request.refreshToken)
        return ResponseEntity.noContent().build()
    }
}

@RestController
@RequestMapping("/user")
@Tag(name = "Users")
class UserController(
    private val authService: AuthService,
) {
    @GetMapping
    @Operation(summary = "Get the signed-in user")
    @SecurityRequirement(name = BEARER_SCHEME)
    fun me(): UserResponse = authService.currentUser()

    @DeleteMapping
    @Operation(
        summary = "Permanently delete the signed-in user's account",
        description =
            "Reauthenticate with the same social account. Provide a fresh Apple or Google authorization code when available. " +
                "No recovery period; all account-owned data and sessions are removed. A subsequent signup creates a new account.",
    )
    @SecurityRequirement(name = BEARER_SCHEME)
    @ApiResponses(
        value = [
            ApiResponse(
                responseCode = "204",
                description = "Account and owned data deleted; the header reports the separate provider revocation outcome.",
                headers = [
                    Header(
                        name = "X-OAuth-Revocation-Status",
                        schema =
                            Schema(
                                allowableValues = [
                                    "revoked",
                                    "not_attempted",
                                    "manual_action_required",
                                    "client_action_required",
                                ],
                            ),
                    ),
                ],
            ),
            ApiResponse(responseCode = "400", description = "Invalid request."),
            ApiResponse(responseCode = "401", description = "Session invalid, reauthentication failed, or previous deletion completed."),
            ApiResponse(responseCode = "503", description = "Same-account verification unavailable; account retained."),
        ],
    )
    fun delete(
        @Valid @RequestBody request: AccountDeletionRequest,
    ): ResponseEntity<Void> {
        val status = authService.deleteCurrentUser(request)
        return ResponseEntity.noContent().header("X-OAuth-Revocation-Status", status.headerValue).build()
    }
}

@RestController
@RequestMapping("/users/me")
@Tag(name = "Users")
class LegacyUserController(
    private val authService: AuthService,
) {
    @GetMapping
    @Operation(summary = "Get the signed-in user (deprecated)", description = "Use GET /user instead.", deprecated = true)
    @SecurityRequirement(name = BEARER_SCHEME)
    fun me(): UserResponse = authService.currentUser()
}
