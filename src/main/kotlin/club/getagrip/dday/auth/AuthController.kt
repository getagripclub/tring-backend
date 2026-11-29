package club.getagrip.dday.auth

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController

@RestController
@Tag(name = "Auth")
class AuthController(
    private val authService: AuthService,
) {
    @PostMapping("/auth/signup")
    @Operation(summary = "Create an account and start a session")
    fun signup(
        @Valid @RequestBody request: SignupRequest,
    ): ResponseEntity<TokenResponse> = ResponseEntity.status(HttpStatus.CREATED).body(authService.signup(request.email, request.password))

    @PostMapping("/auth/login")
    @Operation(summary = "Start a session with email and password")
    fun login(
        @Valid @RequestBody request: LoginRequest,
    ): TokenResponse = authService.login(request.email, request.password)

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
