package club.getagrip.tring.auth

import org.springframework.core.env.Environment

/** Optional configuration from existing process environment or Spring properties. */
class AppleRevocationCredentials(
    val clientId: String,
    val clientSecret: String,
) {
    override fun toString(): String = "AppleRevocationCredentials([redacted])"

    companion object {
        fun resolve(
            environment: Environment,
            properties: OAuthProperties,
        ) = AppleRevocationCredentials(
            environment.getProperty("tring.auth.oauth.apple-revocation-client-id")
                ?: properties.appleRevocationClientId.ifBlank {
                    environment.getProperty("OAUTH_APPLE_REVOCATION_CLIENT_ID").orEmpty()
                },
            environment.getProperty("tring.auth.oauth.apple-revocation-client-secret")
                ?: properties.appleRevocationClientSecret.ifBlank {
                    environment.getProperty("OAUTH_APPLE_REVOCATION_CLIENT_SECRET").orEmpty()
                },
        )
    }
}
