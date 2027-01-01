package club.getagrip.tring.auth

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.ECDSASigner
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import org.springframework.core.env.Environment
import java.security.KeyFactory
import java.security.interfaces.ECPrivateKey
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Instant
import java.util.Base64
import java.util.Date

/** Optional server-owned credentials; the signing key is never a provider user's token. */
class AppleRevocationCredentials(
    val clientId: String,
    val clientSecret: String,
    private val teamId: String = "",
    private val keyId: String = "",
    private val privateKeyBase64: String = "",
) {
    override fun toString(): String = "AppleRevocationCredentials([redacted])"

    internal fun hasRequiredSettings(): Boolean =
        clientId.isNotBlank() &&
            if (listOf(teamId, keyId, privateKeyBase64).all { it.isBlank() }) {
                clientSecret.isNotBlank()
            } else {
                listOf(teamId, keyId, privateKeyBase64).all { it.isNotBlank() }
            }

    fun secretAt(now: Instant): String? {
        // Only use legacy static secrets when no dynamic key option was configured.
        if (listOf(teamId, keyId, privateKeyBase64).all { it.isBlank() }) return clientSecret.trim().ifEmpty { null }
        if (listOf(teamId, keyId, privateKeyBase64, clientId).any { it.isBlank() }) return null
        return runCatching {
            val key =
                KeyFactory
                    .getInstance("EC")
                    .generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(privateKeyBase64.trim()))) as ECPrivateKey
            val claims =
                JWTClaimsSet
                    .Builder()
                    .issuer(teamId.trim())
                    .subject(clientId.trim())
                    .audience("https://appleid.apple.com")
                    .issueTime(Date.from(now))
                    .expirationTime(Date.from(now.plusSeconds(300)))
                    .build()
            SignedJWT(JWSHeader.Builder(JWSAlgorithm.ES256).keyID(keyId.trim()).build(), claims)
                .also {
                    it.sign(ECDSASigner(key))
                }.serialize()
        }.getOrNull()
    }

    companion object {
        fun resolve(
            environment: Environment,
            properties: OAuthProperties,
        ) = AppleRevocationCredentials(
            oauthSetting(environment, "apple-revocation-client-id", properties.appleRevocationClientId, "OAUTH_APPLE_REVOCATION_CLIENT_ID"),
            oauthSetting(
                environment,
                "apple-revocation-client-secret",
                properties.appleRevocationClientSecret,
                "OAUTH_APPLE_REVOCATION_CLIENT_SECRET",
            ),
            oauthSetting(environment, "apple-revocation-team-id", properties.appleRevocationTeamId, "OAUTH_APPLE_REVOCATION_TEAM_ID"),
            oauthSetting(environment, "apple-revocation-key-id", properties.appleRevocationKeyId, "OAUTH_APPLE_REVOCATION_KEY_ID"),
            oauthSetting(
                environment,
                "apple-revocation-private-key-base64",
                properties.appleRevocationPrivateKeyBase64,
                "OAUTH_APPLE_REVOCATION_PRIVATE_KEY_BASE64",
            ),
        )
    }
}
