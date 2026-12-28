package club.getagrip.tring.auth

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.jdbc.core.simple.JdbcClient
import tools.jackson.databind.json.JsonMapper
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    args = ["--JWT_ACCESS_TTL=2m", "--JWT_REFRESH_TTL=3d"],
)
class AuthTtlTest(
    @Autowired private val jdbc: JdbcClient,
) {
    @field:LocalServerPort
    var port: Int = 0

    private val http: AuthHttp by lazy { AuthHttp(port) }
    private val mapper = JsonMapper.builder().build()

    @Test
    fun `access and refresh ttls come from the environment`() {
        val created = http.post("/auth/oauth/google", oauthLoginJson("ttl-user", "ttl@example.com"))
        assertThat(created.status).isEqualTo(200)
        assertThat(mapper.readTree(created.body).path("expiresIn").asLong()).isEqualTo(120)

        val expiresAt =
            jdbc
                .sql("SELECT expires_at FROM refresh_token")
                .query(OffsetDateTime::class.java)
                .single()
                .toInstant()
        val expected = Instant.now().plus(Duration.ofDays(3))
        assertThat(expiresAt).isBetween(expected.minus(Duration.ofMinutes(2)), expected.plus(Duration.ofMinutes(2)))
    }
}
