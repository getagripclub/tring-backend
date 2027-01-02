package club.getagrip.tring.auth

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.time.Instant
import java.util.UUID

@Schema(
    description =
        "Provider token exchange. token is an id_token for Google and Apple, " +
            "and an access_token for Kakao and Naver.",
)
data class OAuthLoginRequest(
    @field:NotBlank(message = "is required")
    @field:Size(max = OAUTH_TOKEN_MAX_LENGTH, message = "is invalid")
    @field:Schema(
        description = "Google or Apple id_token, or Kakao or Naver access_token.",
        example = "eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJ1c2VyIn0.signature",
    )
    val token: String = "",
    @field:Size(max = OAUTH_NONCE_MAX_LENGTH, message = "is invalid")
    @field:Schema(
        description =
            "Apple only. Matches the id_token nonce claim, or the claim is the lowercase hex " +
                "SHA-256 or unpadded base64url SHA-256 of this value.",
        nullable = true,
    )
    val nonce: String? = null,
    @field:Size(max = OAUTH_NAME_MAX_LENGTH, message = "must be at most 100 characters")
    @field:Schema(
        description = "Apple only. Stored as the nickname when the user is created.",
        nullable = true,
    )
    val name: String? = null,
    @field:Valid
    @field:Schema(description = "Client-generated installation identifier and platform. Optional for older clients.", nullable = true)
    val device: DeviceRegistration? = null,
) {
    override fun toString(): String = "OAuthLoginRequest([redacted])"
}

data class AccountDeletionRequest(
    @field:NotBlank
    val provider: String = "",
    @field:NotBlank
    @field:Size(max = OAUTH_TOKEN_MAX_LENGTH)
    val token: String = "",
    @field:Size(max = OAUTH_NONCE_MAX_LENGTH)
    val nonce: String? = null,
    @field:Size(max = OAUTH_TOKEN_MAX_LENGTH)
    val appleAuthorizationCode: String? = null,
    @field:Size(max = OAUTH_TOKEN_MAX_LENGTH)
    val googleAuthorizationCode: String? = null,
) {
    override fun toString(): String = "AccountDeletionRequest([redacted])"
}

data class RefreshTokenRequest(
    @field:NotBlank(message = "is required")
    @field:Size(max = 512, message = "is invalid")
    val refreshToken: String = "",
) {
    override fun toString(): String = "RefreshTokenRequest([redacted])"
}

data class UserResponse(
    val id: UUID,
    val email: String?,
    val nickname: String?,
    val createdAt: Instant,
) {
    override fun toString(): String = "UserResponse([redacted])"
}

data class TokenResponse(
    val accessToken: String,
    val refreshToken: String,
    val tokenType: String,
    val expiresIn: Long,
    val user: UserResponse,
) {
    override fun toString(): String = "TokenResponse([redacted])"
}

enum class DevicePlatform {
    WEB,
    IOS,
    ANDROID,
}

data class DeviceRegistration(
    val installationId: UUID,
    val platform: DevicePlatform,
) {
    override fun toString(): String = "DeviceRegistration([redacted])"
}
