package club.getagrip.tring.auth

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.core.env.SystemEnvironmentPropertySource
import org.springframework.mock.env.MockEnvironment

class AppleRevocationCredentialsTest {
    @Test
    fun `dynamic p8 creates short lived ES256 client secret with required claims`() {
        val pair =
            java.security.KeyPairGenerator
                .getInstance("EC")
                .apply {
                    initialize(java.security.spec.ECGenParameterSpec("secp256r1"))
                }.generateKeyPair()
        val encoded =
            java.util.Base64
                .getEncoder()
                .encodeToString(pair.private.encoded)
        val now = java.time.Instant.parse("2026-12-29T00:00:00Z")
        val credentials = AppleRevocationCredentials("native-client", "legacy", "TEAM123456", "KEY1234567", encoded)
        val signed =
            com.nimbusds.jwt.SignedJWT
                .parse(checkNotNull(credentials.secretAt(now)))
        assertThat(signed.header.algorithm).isEqualTo(com.nimbusds.jose.JWSAlgorithm.ES256)
        assertThat(signed.header.keyID).isEqualTo("KEY1234567")
        assertThat(signed.jwtClaimsSet.issuer).isEqualTo("TEAM123456")
        assertThat(signed.jwtClaimsSet.subject).isEqualTo("native-client")
        assertThat(signed.jwtClaimsSet.audience).containsExactly("https://appleid.apple.com")
        assertThat(signed.jwtClaimsSet.issueTime.toInstant()).isEqualTo(now)
        assertThat(signed.jwtClaimsSet.expirationTime.toInstant()).isEqualTo(now.plusSeconds(300))
        assertThat(
            signed.verify(
                com.nimbusds.jose.crypto
                    .ECDSAVerifier(pair.public as java.security.interfaces.ECPublicKey),
            ),
        ).isTrue()
        assertThat(credentials.toString()).doesNotContain(encoded, "legacy")
    }

    @Test
    fun `partial dynamic config does not reuse stale legacy JWT`() {
        val credentials = AppleRevocationCredentials("native-client", "legacy", teamId = "TEAM123456")
        assertThat(credentials.secretAt(java.time.Instant.EPOCH)).isNull()
    }

    @Test
    fun `optional short environment aliases resolve from existing process environment`() {
        val environment = MockEnvironment()
        environment.propertySources.addFirst(
            SystemEnvironmentPropertySource(
                "test-env",
                mapOf(
                    "OAUTH_APPLE_REVOCATION_CLIENT_ID" to "synthetic-client",
                    "OAUTH_APPLE_REVOCATION_CLIENT_SECRET" to "synthetic-secret",
                ),
            ),
        )
        val result = AppleRevocationCredentials.resolve(environment, OAuthProperties())
        assertThat(result.clientId).isEqualTo("synthetic-client")
        assertThat(result.clientSecret).isEqualTo("synthetic-secret")
        assertThat(result.toString()).doesNotContain("synthetic-secret")
    }

    @Test
    fun `explicit Spring properties override process aliases`() {
        val environment =
            MockEnvironment()
                .withProperty("OAUTH_APPLE_REVOCATION_CLIENT_ID", "alias-client")
                .withProperty("OAUTH_APPLE_REVOCATION_CLIENT_SECRET", "alias-secret")
                .withProperty("tring.auth.oauth.apple-revocation-client-id", "explicit-client")
                .withProperty("tring.auth.oauth.apple-revocation-client-secret", "explicit-secret")
        val result = AppleRevocationCredentials.resolve(environment, OAuthProperties())
        assertThat(result.clientId).isEqualTo("explicit-client")
        assertThat(result.clientSecret).isEqualTo("explicit-secret")
    }

    @Test
    fun `bound configuration is supported without any alias`() {
        val properties =
            OAuthProperties().also {
                it.appleRevocationClientId = "bound-client"
                it.appleRevocationClientSecret = "bound-secret"
            }
        val result = AppleRevocationCredentials.resolve(MockEnvironment(), properties)
        assertThat(result.clientId).isEqualTo("bound-client")
        assertThat(result.clientSecret).isEqualTo("bound-secret")
    }

    @Test
    fun `absent values stay empty and do not affect other OAuth configuration`() {
        val properties = OAuthProperties().also { it.googleClientIds = "existing-google-client" }
        val result = AppleRevocationCredentials.resolve(MockEnvironment(), properties)
        assertThat(result.clientId).isEmpty()
        assertThat(result.clientSecret).isEmpty()
        assertThat(properties.isConfigured(OAuthProvider.GOOGLE)).isTrue()
    }
}
