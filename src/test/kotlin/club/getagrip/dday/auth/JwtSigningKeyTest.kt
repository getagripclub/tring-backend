package club.getagrip.dday.auth

import club.getagrip.dday.DdayApplication
import club.getagrip.dday.auth.config.requirePositiveTtl
import club.getagrip.dday.auth.service.JwtSigningKeys
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.mock.env.MockEnvironment
import org.springframework.web.client.RestClient
import java.time.Duration

@ExtendWith(OutputCaptureExtension::class)
class JwtSigningKeyTest {
    @Test
    fun `configured secret is the hmac key`() {
        val secret = "test-jwt-secret-key-at-least-32-bytes"
        val key = JwtSigningKeys.resolve(MockEnvironment(), secret)

        assertThat(key.encoded).isEqualTo(secret.toByteArray())
        assertThat(key.algorithm).isEqualTo("HmacSHA256")
    }

    @Test
    fun `missing secret outside prod is an ephemeral key`() {
        val first = JwtSigningKeys.resolve(MockEnvironment(), "  ")
        val second = JwtSigningKeys.resolve(MockEnvironment(), "")

        assertThat(first.encoded).hasSize(JwtSigningKeys.MIN_BYTES)
        assertThat(second.encoded).hasSize(JwtSigningKeys.MIN_BYTES)
        assertThat(second.encoded).isNotEqualTo(first.encoded)
    }

    @Test
    fun `short secret is rejected`() {
        assertThatThrownBy { JwtSigningKeys.resolve(MockEnvironment(), "too-short") }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessage("JWT_SECRET must be at least 32 bytes")
    }

    @Test
    fun `ttl shorter than one second is rejected`() {
        assertThatThrownBy { requirePositiveTtl(Duration.ZERO, "JWT_ACCESS_TTL") }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessage("JWT_ACCESS_TTL must be at least 1 second")
    }

    @Test
    fun `prod profile fails fast when JWT_SECRET is missing`() {
        assertThatThrownBy {
            SpringApplicationBuilder(DdayApplication::class.java).run(
                "--spring.profiles.active=prod",
                "--dday.auth.jwt-secret=",
                "--server.port=0",
                "--dday.holidays.scheduling-enabled=false",
            )
        }.hasStackTraceContaining("JWT_SECRET is required when the prod profile is active")
    }

    @Test
    fun `short JWT_SECRET fails fast`() {
        assertThatThrownBy {
            SpringApplicationBuilder(DdayApplication::class.java).run(
                "--dday.auth.jwt-secret=short",
                "--server.port=0",
                "--dday.holidays.scheduling-enabled=false",
            )
        }.hasStackTraceContaining("JWT_SECRET must be at least 32 bytes")
    }

    @Test
    fun `missing secret outside prod starts and can sign in`(output: CapturedOutput) {
        val app =
            SpringApplicationBuilder(DdayApplication::class.java).run(
                "--dday.auth.jwt-secret=",
                "--server.port=0",
                "--dday.holidays.scheduling-enabled=false",
                "--dday.auth.oauth.verifier=stub",
                "--dday.auth.oauth.google-client-ids=test-google-client",
            )
        try {
            assertThat(output).contains("ephemeral signing key")
            val port = app.environment.getProperty("local.server.port")
            val response =
                RestClient
                    .builder()
                    .baseUrl("http://127.0.0.1:$port")
                    .build()
                    .post()
                    .uri("/auth/oauth/google")
                    .header("Content-Type", "application/json")
                    .body(oauthLoginJson("ephemeral-user", "ephemeral@example.com"))
                    .exchange { _, incoming ->
                        incoming.statusCode.value() to (incoming.bodyTo(String::class.java) ?: "")
                    }
            assertThat(response.first).isEqualTo(200)
            assertThat(response.second).contains("accessToken")
        } finally {
            app.close()
        }
    }
}
