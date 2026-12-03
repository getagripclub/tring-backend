package club.getagrip.dday.auth.service

import club.getagrip.dday.auth.domain.OAuthIdentity
import club.getagrip.dday.auth.domain.OAuthProvider
import club.getagrip.dday.auth.domain.OAuthTokenRejectedException
import club.getagrip.dday.auth.domain.oauthSubject
import com.nimbusds.jose.JOSEException
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.crypto.RSASSAVerifier
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import java.security.MessageDigest
import java.text.ParseException
import java.time.Clock
import java.time.Duration
import java.util.Base64
import java.util.Date

class IdTokenVerifier(
    private val keys: JwksKeySource,
    private val clock: Clock = Clock.systemUTC(),
    private val skew: Duration = Duration.ofSeconds(60),
) {
    fun verify(
        provider: OAuthProvider,
        idToken: String,
        clientIds: Set<String>,
        nonce: String?,
    ): OAuthIdentity {
        if (!provider.usesIdToken || clientIds.isEmpty()) {
            throw OAuthTokenRejectedException()
        }
        val signed =
            try {
                SignedJWT.parse(idToken)
            } catch (_: ParseException) {
                throw OAuthTokenRejectedException()
            }
        val header = signed.header
        if (header.algorithm != JWSAlgorithm.RS256 || header.jwk != null || !header.criticalParams.isNullOrEmpty()) {
            throw OAuthTokenRejectedException()
        }
        val kid = header.keyID?.takeIf { it.isNotBlank() } ?: throw OAuthTokenRejectedException()
        val publicKey =
            keys.rsaKey(provider, kid, refresh = false)
                ?: keys.rsaKey(provider, kid, refresh = true)
                ?: throw OAuthTokenRejectedException()
        val verified =
            try {
                signed.verify(RSASSAVerifier(publicKey))
            } catch (_: JOSEException) {
                throw OAuthTokenRejectedException()
            }
        if (!verified) {
            throw OAuthTokenRejectedException()
        }
        val claims =
            try {
                signed.jwtClaimsSet
            } catch (_: ParseException) {
                throw OAuthTokenRejectedException()
            }
        validateTimes(claims.expirationTime, claims.notBeforeTime, claims.issueTime)
        val issuer = claims.issuer
        if (issuer.isNullOrBlank() || issuer !in provider.issuers) {
            throw OAuthTokenRejectedException()
        }
        val audience = claims.audience ?: emptyList()
        if (audience.none { it in clientIds }) {
            throw OAuthTokenRejectedException()
        }
        val subject = oauthSubject(claims.subject ?: "") ?: throw OAuthTokenRejectedException()
        if (nonce != null && !nonceMatches(nonce, stringClaim(claims, "nonce"))) {
            throw OAuthTokenRejectedException()
        }
        val email = if (emailVerified(claims)) stringClaim(claims, "email") else null
        val nickname = if (provider == OAuthProvider.GOOGLE) stringClaim(claims, "name") else null
        return OAuthIdentity(providerUserId = subject, email = email, nickname = nickname)
    }

    private fun validateTimes(
        expiration: Date?,
        notBefore: Date?,
        issuedAt: Date?,
    ) {
        val expiresAt = expiration?.toInstant() ?: throw OAuthTokenRejectedException()
        val now = clock.instant()
        if (expiresAt.isBefore(now.minus(skew))) {
            throw OAuthTokenRejectedException()
        }
        val latest = now.plus(skew)
        if (notBefore != null && notBefore.toInstant().isAfter(latest)) {
            throw OAuthTokenRejectedException()
        }
        if (issuedAt != null && issuedAt.toInstant().isAfter(latest)) {
            throw OAuthTokenRejectedException()
        }
    }

    private fun emailVerified(claims: JWTClaimsSet): Boolean {
        val value = claims.getClaim("email_verified") ?: return true
        return when (value) {
            is Boolean -> value
            is String -> value.equals("true", ignoreCase = true)
            else -> false
        }
    }

    private fun stringClaim(
        claims: JWTClaimsSet,
        name: String,
    ): String? =
        try {
            claims.getStringClaim(name)?.trim()?.ifEmpty { null }
        } catch (_: ParseException) {
            null
        }

    private fun nonceMatches(
        presented: String,
        claim: String?,
    ): Boolean {
        if (claim.isNullOrBlank()) {
            return false
        }
        if (same(claim, presented)) {
            return true
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(presented.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString(separator = "") { byte -> "%02x".format(byte) }
        if (same(claim, hex)) {
            return true
        }
        val base64Url = Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        return same(claim, base64Url)
    }

    private fun same(
        left: String,
        right: String,
    ): Boolean {
        val digest = MessageDigest.getInstance("SHA-256")
        val leftHash = digest.digest(left.toByteArray(Charsets.UTF_8))
        val rightHash = digest.digest(right.toByteArray(Charsets.UTF_8))
        return MessageDigest.isEqual(leftHash, rightHash)
    }
}
