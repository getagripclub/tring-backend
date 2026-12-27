package club.getagrip.tring.auth

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class AccessTokenTest {
    private val sessionId = UUID.fromString("22222222-2222-2222-2222-222222222222")
    private val userId = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val key = SecretKeySpec("test-jwt-secret-key-at-least-32-bytes".toByteArray(), "HmacSHA256")
    private val start = Instant.parse("2026-01-01T00:00:00Z")
    private val clock = MutableClock(start)
    private val tokens = AccessTokens(key, Duration.ofMinutes(30), clock)

    @Test
    fun `a signed access token verifies without a store`() {
        val token = tokens.issue(userId, sessionId)

        assertThat(token.split('.')).hasSize(3)
        assertThat(tokens.verify(token)).isEqualTo(AccessTokenIdentity(userId, sessionId))
    }

    @Test
    fun `access token expires at the configured ttl`() {
        val token = tokens.issue(userId, sessionId)

        clock.instant = start.plus(Duration.ofMinutes(30)).minusSeconds(1)
        assertThat(tokens.verify(token)).isEqualTo(AccessTokenIdentity(userId, sessionId))

        clock.instant = start.plus(Duration.ofMinutes(30))
        assertThat(tokens.verify(token)).isNull()
    }

    @Test
    fun `signed legacy token without session id is rejected`() {
        val encoder =
            java.util.Base64
                .getUrlEncoder()
                .withoutPadding()
        val header = encoder.encodeToString("""{"alg":"HS256","typ":"JWT"}""".toByteArray())
        val claims =
            encoder.encodeToString(
                """{"sub":"$userId","iat":${start.epochSecond},"exp":${start.plusSeconds(60).epochSecond}}""".toByteArray(),
            )
        val input = "$header.$claims"
        val signature = Mac.getInstance("HmacSHA256").apply { init(key) }.doFinal(input.toByteArray())
        assertThat(tokens.verify("$input.${encoder.encodeToString(signature)}")).isNull()
    }

    @Test
    fun `tampered signature and alg none are rejected`() {
        val token = tokens.issue(userId, sessionId)
        val parts = token.split('.')
        // A 32-byte HMAC ends on a partial base64 quantum, so the final character can
        // change without changing the decoded signature. Flip the first character.
        val flipped = parts[2].replaceFirstChar { if (it == 'A') 'B' else 'A' }
        assertThat(tokens.verify("${parts[0]}.${parts[1]}.$flipped")).isNull()

        val noneHeader =
            java.util.Base64
                .getUrlEncoder()
                .withoutPadding()
                .encodeToString("""{"alg":"none","typ":"JWT"}""".toByteArray())
        assertThat(tokens.verify("$noneHeader.${parts[1]}.${parts[2]}")).isNull()
        assertThat(tokens.verify("not-a-jwt")).isNull()
    }

    private class MutableClock(
        var instant: Instant,
    ) : Clock() {
        override fun getZone() = ZoneOffset.UTC

        override fun withZone(zone: java.time.ZoneId) = this

        override fun instant(): Instant = instant
    }
}
