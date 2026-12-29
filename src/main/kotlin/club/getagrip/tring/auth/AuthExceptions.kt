package club.getagrip.tring.auth

import club.getagrip.tring.error.ApiException
import org.springframework.http.HttpStatus

internal class UnsupportedOAuthProviderException :
    ApiException(
        HttpStatus.BAD_REQUEST,
        "Unsupported OAuth provider",
        "UNSUPPORTED_OAUTH_PROVIDER",
    )

internal class OAuthProviderNotConfiguredException(
    provider: OAuthProvider,
) : ApiException(
        HttpStatus.SERVICE_UNAVAILABLE,
        "${provider.displayName} sign-in is not configured",
        "OAUTH_PROVIDER_NOT_CONFIGURED",
    )

internal class OAuthSignInUnavailableException(
    provider: OAuthProvider,
) : ApiException(
        HttpStatus.SERVICE_UNAVAILABLE,
        "${provider.displayName} sign-in is unavailable",
        "OAUTH_PROVIDER_UNAVAILABLE",
    )

internal class AuthenticationRequiredException :
    ApiException(
        HttpStatus.UNAUTHORIZED,
        MESSAGE,
        CODE,
    ) {
    companion object {
        const val MESSAGE = "Authentication is required"
        const val CODE = "AUTHENTICATION_REQUIRED"
    }
}

internal class InvalidOAuthTokenException :
    ApiException(
        HttpStatus.UNAUTHORIZED,
        "OAuth token is invalid",
        "INVALID_OAUTH_TOKEN",
    )

internal class AppleAuthorizationCodeRequiredException :
    ApiException(HttpStatus.BAD_REQUEST, "Apple authorization code is required", "APPLE_AUTHORIZATION_CODE_REQUIRED")

internal class AppleRevocationUnavailableException :
    ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Apple account revocation is unavailable", "APPLE_REVOCATION_UNAVAILABLE")

internal class InvalidRefreshTokenException :
    ApiException(
        HttpStatus.UNAUTHORIZED,
        "Refresh token is invalid",
        "INVALID_REFRESH_TOKEN",
    )

internal class AccountAlreadyRegisteredException :
    ApiException(
        HttpStatus.CONFLICT,
        "동일 계정의 가입이 이미 완료되었습니다. 다시 로그인해 주세요.",
        "ACCOUNT_ALREADY_REGISTERED",
    )
