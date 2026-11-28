package club.getagrip.dday.auth

import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.time.Instant
import java.util.UUID

data class SignupRequest(
    @field:NotBlank(message = "is required")
    @field:Email(message = "must be a valid email address")
    @field:Size(max = 320, message = "must be at most 320 characters")
    val email: String = "",
    @field:NotBlank(message = "is required")
    @field:Size(min = 8, max = 72, message = "must be between 8 and 72 characters")
    val password: String = "",
)

data class LoginRequest(
    @field:NotBlank(message = "is required")
    @field:Size(max = 320, message = "must be at most 320 characters")
    val email: String = "",
    @field:NotBlank(message = "is required")
    @field:Size(max = 72, message = "must be at most 72 characters")
    val password: String = "",
)

data class RefreshTokenRequest(
    @field:NotBlank(message = "is required")
    @field:Size(max = 512, message = "is invalid")
    val refreshToken: String = "",
)

data class UserResponse(
    val id: UUID,
    val email: String,
    val createdAt: Instant,
)

data class TokenResponse(
    val accessToken: String,
    val refreshToken: String,
    val tokenType: String,
    val expiresIn: Long,
    val user: UserResponse,
)
