package club.getagrip.dday.auth.controller

import club.getagrip.dday.auth.config.BEARER_SCHEME
import club.getagrip.dday.auth.domain.OAuthProvider
import club.getagrip.dday.auth.dto.OAuthLoginRequest
import club.getagrip.dday.auth.dto.RefreshTokenRequest
import club.getagrip.dday.auth.dto.TokenResponse
import club.getagrip.dday.auth.dto.UserResponse
import club.getagrip.dday.auth.service.AuthService
import club.getagrip.dday.common.error.RequestRejectedException
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController

@RestController
@Tag(name = "Auth")
class AuthController(
    private val authService: AuthService,
) {
    @PostMapping("/auth/oauth/{provider}")
    @Operation(
        summary = "Exchange a provider token for a session",
        description =
            "provider is google, naver, kakao, or apple. " +
                "Google and Apple: token is an id_token. The signature is checked against the provider JWKS, " +
                "and iss, aud (a configured client id), and exp are checked. " +
                "Kakao: token is an access_token for https://kapi.kakao.com/v2/user/me. " +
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
                ?: throw RequestRejectedException(HttpStatus.BAD_REQUEST, "Unsupported OAuth provider")
        return authService.loginWithProvider(resolved, request)
    }

    @PostMapping("/auth/refresh")
    @Operation(summary = "Rotate the refresh token and issue a new access token")
    fun refresh(
        @Valid @RequestBody request: RefreshTokenRequest,
    ): TokenResponse = authService.refresh(request.refreshToken)

    @PostMapping("/auth/logout")
    @Operation(summary = "Delete the presented refresh token")
    fun logout(
        @Valid @RequestBody request: RefreshTokenRequest,
    ): ResponseEntity<Void> {
        authService.logout(request.refreshToken)
        return ResponseEntity.noContent().build()
    }
}

@RestController
@Tag(name = "Users")
class UserController(
    private val authService: AuthService,
) {
    @GetMapping("/users/me")
    @Operation(summary = "Get the signed-in user")
    @SecurityRequirement(name = BEARER_SCHEME)
    fun me(): UserResponse = authService.currentUser()
}
