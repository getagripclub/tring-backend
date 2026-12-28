package club.getagrip.tring.auth

import tools.jackson.databind.DatabindException
import tools.jackson.databind.json.JsonMapper
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.util.Base64
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.SecretKey

data class AccessTokenIdentity(
    val userId: UUID,
    val sessionId: UUID,
)

class AccessTokens(
    private val key: SecretKey,
    private val ttl: Duration,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val mapper = JsonMapper.builder().build()
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val decoder = Base64.getUrlDecoder()

    fun issue(
        userId: UUID,
        sessionId: UUID,
    ): String {
        val now = clock.instant()
        val header = encode(mapper.writeValueAsBytes(JwtHeader()))
        val claims =
            JwtClaims(
                sub = userId.toString(),
                sid = sessionId.toString(),
                iat = now.epochSecond,
                exp = now.plus(ttl).epochSecond,
                jti = UUID.randomUUID().toString(),
            )
        val payload = encode(mapper.writeValueAsBytes(claims))
        val signingInput = "$header.$payload"
        val signature = encode(hmac(signingInput.toByteArray(Charsets.UTF_8)))
        return "$signingInput.$signature"
    }

    fun verify(token: String): AccessTokenIdentity? {
        if (token.length > MAX_TOKEN_LENGTH) {
            return null
        }
        val parts = token.split('.')
        if (parts.size != 3 || parts.any { it.isEmpty() }) {
            return null
        }
        val signed = "${parts[0]}.${parts[1]}"
        val actual = decode(parts[2]) ?: return null
        val expected = hmac(signed.toByteArray(Charsets.UTF_8))
        if (!MessageDigest.isEqual(expected, actual)) {
            return null
        }
        val header = read(decode(parts[0]) ?: return null, JwtHeader::class.java) ?: return null
        if (header.alg != "HS256") {
            return null
        }
        val claims = read(decode(parts[1]) ?: return null, JwtClaims::class.java) ?: return null
        val subject = claims.sub ?: return null
        val sessionId = claims.sid ?: return null
        val expiresAt = claims.exp ?: return null
        if (clock.instant().epochSecond >= expiresAt) {
            return null
        }
        return try {
            AccessTokenIdentity(UUID.fromString(subject), UUID.fromString(sessionId))
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun hmac(data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(key)
        return mac.doFinal(data)
    }

    private fun encode(value: ByteArray): String = encoder.encodeToString(value)

    private fun decode(value: String): ByteArray? =
        try {
            decoder.decode(value)
        } catch (_: IllegalArgumentException) {
            null
        }

    private fun <T> read(
        bytes: ByteArray,
        type: Class<T>,
    ): T? =
        try {
            mapper.readValue(bytes, type)
        } catch (_: DatabindException) {
            null
        }

    private data class JwtHeader(
        val alg: String = "HS256",
        val typ: String = "JWT",
    )

    private data class JwtClaims(
        val sub: String? = null,
        val sid: String? = null,
        val iat: Long? = null,
        val exp: Long? = null,
        val jti: String? = null,
    )

    private companion object {
        const val MAX_TOKEN_LENGTH = 4096
    }
}
