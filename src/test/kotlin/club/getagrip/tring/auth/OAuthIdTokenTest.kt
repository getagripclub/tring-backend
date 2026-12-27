package club.getagrip.tring.auth

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.MACSigner
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestClient
import java.security.MessageDigest
import java.security.interfaces.RSAPublicKey
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import java.util.Date

class OAuthIdTokenTest {
    private val clock = Clock.fixed(Instant.parse("2026-06-01T00:00:00Z"), ZoneOffset.UTC)
    private val key: RSAKey = RSAKeyGenerator(2048).keyID(KID).generate()
    private val verifier = IdTokenVerifier(FixedJwks(key.toRSAPublicKey()), clock)

    @Test
    fun `google id token is accepted for a configured audience`() {
        val token =
            sign(
                issuer = "accounts.google.com",
                audience = listOf("other-client", "test-google-client"),
                email = "person@example.com",
                emailVerified = true,
                name = "Ada",
            )

        val identity = verifier.verify(OAuthProvider.GOOGLE, token, setOf("test-google-client"), nonce = null)

        assertThat(identity.providerUserId).isEqualTo(SUBJECT)
        assertThat(identity.email).isEqualTo("person@example.com")
        assertThat(identity.nickname).isEqualTo("Ada")
    }

    @Test
    fun `apple id token ignores the name claim and checks the nonce`() {
        val rawNonce = "raw-nonce-value"
        val digest = MessageDigest.getInstance("SHA-256").digest(rawNonce.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString(separator = "") { byte -> "%02x".format(byte) }
        val token =
            sign(
                issuer = "https://appleid.apple.com",
                audience = listOf("club.getagrip.tring"),
                email = "ada@apple.com",
                emailVerified = "true",
                name = "From Token",
                nonce = hex,
            )

        val identity =
            verifier.verify(
                OAuthProvider.APPLE,
                token,
                setOf("club.getagrip.tring"),
                nonce = rawNonce,
            )

        assertThat(identity.providerUserId).isEqualTo(SUBJECT)
        assertThat(identity.email).isEqualTo("ada@apple.com")
        assertThat(identity.nickname).isNull()

        val base64Url = Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        val encoded =
            sign(
                issuer = "https://appleid.apple.com",
                audience = listOf("club.getagrip.tring"),
                nonce = base64Url,
                name = null,
                email = null,
            )
        assertThat(
            verifier
                .verify(OAuthProvider.APPLE, encoded, setOf("club.getagrip.tring"), nonce = rawNonce)
                .providerUserId,
        ).isEqualTo(SUBJECT)

        val exact = sign(issuer = "https://appleid.apple.com", audience = listOf("club.getagrip.tring"), nonce = "same-nonce")
        assertThat(
            verifier
                .verify(OAuthProvider.APPLE, exact, setOf("club.getagrip.tring"), nonce = "same-nonce")
                .email,
        ).isEqualTo("person@example.com")

        assertThatThrownBy {
            verifier.verify(OAuthProvider.APPLE, token, setOf("club.getagrip.tring"), nonce = "other-nonce")
        }.isInstanceOf(OAuthTokenRejectedException::class.java)
    }

    @Test
    fun `an unverified email is dropped and a bad token is rejected`() {
        val unverified =
            sign(
                emailVerified = false,
                name = "Ada",
            )
        val identity = verifier.verify(OAuthProvider.GOOGLE, unverified, setOf("test-google-client"), nonce = null)
        assertThat(identity.email).isNull()
        assertThat(identity.nickname).isEqualTo("Ada")

        val cases =
            listOf(
                sign(audience = listOf("someone-else")),
                sign(issuer = "https://evil.example"),
                sign(expiresAt = clock.instant().minusSeconds(120)),
                sign(kid = "missing"),
                sign(signerKey = RSAKeyGenerator(2048).keyID(KID).generate()),
                sign(algorithm = JWSAlgorithm.HS256),
                sign(embedJwk = true),
                "not-a-jwt",
            )
        for (token in cases) {
            assertThatThrownBy {
                verifier.verify(OAuthProvider.GOOGLE, token, setOf("test-google-client"), nonce = null)
            }.isInstanceOf(OAuthTokenRejectedException::class.java)
        }
    }

    @Test
    fun `expiry allows sixty seconds of clock skew`() {
        val recent = sign(expiresAt = clock.instant().minusSeconds(30))
        assertThat(
            verifier.verify(OAuthProvider.GOOGLE, recent, setOf("test-google-client"), nonce = null).providerUserId,
        ).isEqualTo(SUBJECT)

        val stale = sign(expiresAt = clock.instant().minusSeconds(120))
        assertThatThrownBy {
            verifier.verify(OAuthProvider.GOOGLE, stale, setOf("test-google-client"), nonce = null)
        }.isInstanceOf(OAuthTokenRejectedException::class.java)
    }

    @Test
    fun `jwks is fetched from the provider and cached`() {
        val builder = RestClient.builder()
        val server = MockRestServiceServer.bindTo(builder).build()
        val source = HttpJwksKeySource(builder.build(), clock)
        val jwks = JWKSet(key.toPublicJWK()).toString()
        server
            .expect(requestTo("https://www.googleapis.com/oauth2/v3/certs"))
            .andRespond(withSuccess(jwks, MediaType.APPLICATION_JSON))

        val first = source.rsaKey(OAuthProvider.GOOGLE, KID, refresh = false)
        val second = source.rsaKey(OAuthProvider.GOOGLE, KID, refresh = false)

        assertThat(first).isNotNull
        assertThat(second).isEqualTo(first)
        server.verify()
    }

    @Test
    fun `unknown key ids share refresh budget while rotated keys become available`() {
        val mutable =
            object : Clock() {
                var now = clock.instant()

                override fun getZone() = ZoneOffset.UTC

                override fun withZone(zone: java.time.ZoneId) = this

                override fun instant() = now
            }
        val next = RSAKeyGenerator(2048).keyID("next-key").generate()
        val builder = RestClient.builder()
        val server = MockRestServiceServer.bindTo(builder).build()
        val source = HttpJwksKeySource(builder.build(), mutable)
        val url = "https://www.googleapis.com/oauth2/v3/certs"
        server.expect(requestTo(url)).andRespond(withSuccess(JWKSet(key.toPublicJWK()).toString(), MediaType.APPLICATION_JSON))
        server.expect(requestTo(url)).andRespond(withSuccess(JWKSet(next.toPublicJWK()).toString(), MediaType.APPLICATION_JSON))
        assertThat(source.rsaKey(OAuthProvider.GOOGLE, KID, false)).isNotNull
        repeat(100) { index ->
            assertThat(source.rsaKey(OAuthProvider.GOOGLE, "missing-$index", true)).isNull()
        }
        mutable.now = mutable.now.plusSeconds(61)
        assertThat(source.rsaKey(OAuthProvider.GOOGLE, "next-key", true)).isNotNull
        assertThat(source.rsaKey(OAuthProvider.GOOGLE, "unknown", true)).isNull()
        server.verify()
    }

    private fun sign(
        issuer: String = "https://accounts.google.com",
        audience: List<String> = listOf("test-google-client"),
        expiresAt: Instant = clock.instant().plusSeconds(600),
        email: String? = "person@example.com",
        emailVerified: Any? = true,
        name: String? = "Ada",
        nonce: String? = null,
        kid: String = KID,
        signerKey: RSAKey = key,
        algorithm: JWSAlgorithm = JWSAlgorithm.RS256,
        embedJwk: Boolean = false,
    ): String {
        val header =
            JWSHeader
                .Builder(algorithm)
                .keyID(kid)
                .apply {
                    if (embedJwk) {
                        jwk(signerKey.toPublicJWK())
                    }
                }.build()
        val claims =
            JWTClaimsSet
                .Builder()
                .issuer(issuer)
                .audience(audience)
                .subject(SUBJECT)
                .expirationTime(Date.from(expiresAt))
                .issueTime(Date.from(clock.instant()))
                .apply {
                    if (email != null) {
                        claim("email", email)
                    }
                    if (emailVerified != null) {
                        claim("email_verified", emailVerified)
                    }
                    if (name != null) {
                        claim("name", name)
                    }
                    if (nonce != null) {
                        claim("nonce", nonce)
                    }
                }.build()
        val signed = SignedJWT(header, claims)
        if (algorithm == JWSAlgorithm.HS256) {
            signed.sign(MACSigner(ByteArray(32) { 7 }))
        } else {
            signed.sign(RSASSASigner(signerKey.toRSAPrivateKey()))
        }
        return signed.serialize()
    }

    private class FixedJwks(
        private val publicKey: RSAPublicKey,
    ) : JwksKeySource {
        override fun rsaKey(
            provider: OAuthProvider,
            kid: String,
            refresh: Boolean,
        ): RSAPublicKey? = if (kid == KID) publicKey else null
    }

    private companion object {
        const val KID = "kid-1"
        const val SUBJECT = "provider-subject"
    }
}
