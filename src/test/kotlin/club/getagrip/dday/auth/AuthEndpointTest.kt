package club.getagrip.dday.auth

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.jdbc.core.simple.JdbcClient
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.Duration
import java.time.Instant
import java.util.UUID

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["dday.admin.token=test-admin-token"],
)
class AuthEndpointTest(
    @Autowired private val jdbc: JdbcClient,
) {
    @field:LocalServerPort
    var port: Int = 0

    private val http: AuthHttp by lazy { AuthHttp(port) }
    private val mapper = JsonMapper.builder().build()

    @BeforeEach
    fun clear() {
        jdbc.sql("DELETE FROM dday").update()
        jdbc.sql("DELETE FROM refresh_token").update()
        jdbc.sql("DELETE FROM app_user").update()
    }

    @Test
    fun `signup and login return a session and the current user`() {
        val email = email()
        val created = http.post("/auth/signup", account(email, PASSWORD))
        assertThat(created.status).isEqualTo(201)
        assertThat(created.setCookie).isNull()
        assertThat(created.body).doesNotContain(PASSWORD)
        val signup = mapper.readTree(created.body)
        assertThat(signup.path("tokenType").asString()).isEqualTo("Bearer")
        assertThat(signup.path("expiresIn").asLong()).isEqualTo(1800)
        assertThat(signup.path("user").path("email").asString()).isEqualTo(email)
        assertThat(signup.path("accessToken").asString().split('.')).hasSize(3)
        Instant.parse(signup.path("user").path("createdAt").asString())

        val passwordHash = jdbc.sql("SELECT password_hash FROM app_user").query(String::class.java).single()
        assertThat(passwordHash).startsWith("$2")
        assertThat(passwordHash).isNotEqualTo(PASSWORD)
        val storedHash = jdbc.sql("SELECT token_hash FROM refresh_token").query(String::class.java).single()
        assertThat(storedHash).hasSize(64)
        assertThat(storedHash).isNotEqualTo(signup.path("refreshToken").asString())
        val expiresAt =
            Instant.ofEpochMilli(
                jdbc.sql("SELECT expires_at FROM refresh_token").query(Long::class.java).single(),
            )
        val expected = Instant.now().plus(Duration.ofDays(14))
        assertThat(expiresAt).isBetween(expected.minus(Duration.ofMinutes(2)), expected.plus(Duration.ofMinutes(2)))

        val me = http.get("/users/me", signup.path("accessToken").asString())
        assertThat(me.status).isEqualTo(200)
        assertThat(mapper.readTree(me.body).path("email").asString()).isEqualTo(email)
        assertThat(mapper.readTree(me.body).path("id").asString())
            .isEqualTo(signup.path("user").path("id").asString())

        val loggedIn = mapper.readTree(http.post("/auth/login", account(email, PASSWORD)).body)
        assertThat(loggedIn.path("user").path("id").asString())
            .isEqualTo(signup.path("user").path("id").asString())
        assertThat(loggedIn.path("refreshToken").asString())
            .isNotEqualTo(signup.path("refreshToken").asString())
    }

    @Test
    fun `email is stored in lowercase and cannot be registered twice`() {
        val created = http.post("/auth/signup", account("Person@Example.com", PASSWORD))
        assertThat(created.status).isEqualTo(201)
        assertThat(
            mapper
                .readTree(created.body)
                .path("user")
                .path("email")
                .asString(),
        ).isEqualTo("person@example.com")

        val duplicate = http.post("/auth/signup", account("PERSON@example.com", PASSWORD))
        assertThat(duplicate.status).isEqualTo(409)
        assertThat(duplicate.body).contains("already registered")
        assertThat(count("app_user")).isEqualTo(1)

        val loggedIn = http.post("/auth/login", account("person@example.com", PASSWORD))
        assertThat(loggedIn.status).isEqualTo(200)
    }

    @Test
    fun `invalid signup and login are rejected`() {
        assertThat(http.post("/auth/signup", account("not-an-email", PASSWORD)).status).isEqualTo(400)
        assertThat(http.post("/auth/signup", account(email(), "short")).status).isEqualTo(400)
        assertThat(http.post("/auth/login", "{}").status).isEqualTo(400)
        assertThat(count("app_user")).isZero()

        val email = email()
        http.post("/auth/signup", account(email, PASSWORD))
        val wrongPassword = http.post("/auth/login", account(email, "wrong-password"))
        val unknown = http.post("/auth/login", account(email(), PASSWORD))
        assertThat(wrongPassword.status).isEqualTo(401)
        assertThat(unknown.status).isEqualTo(401)
        assertThat(wrongPassword.body).isEqualTo(unknown.body)
        assertThat(wrongPassword.body).contains("Invalid email or password")
    }

    @Test
    fun `refresh rotates and reuse revokes only that family`() {
        val email = email()
        val first = session(http.post("/auth/signup", account(email, PASSWORD)))
        val second = session(http.post("/auth/login", account(email, PASSWORD)))

        val rotated = session(http.post("/auth/refresh", token(first.refresh)))
        assertThat(rotated.refresh).isNotEqualTo(first.refresh)
        assertThat(rotated.access).isNotEqualTo(first.access)
        assertThat(http.get("/users/me", rotated.access).status).isEqualTo(200)

        val next = session(http.post("/auth/refresh", token(rotated.refresh)))
        val reused = http.post("/auth/refresh", token(first.refresh))
        assertThat(reused.status).isEqualTo(401)
        assertThat(reused.body).contains("Refresh token is invalid")
        assertThat(http.post("/auth/refresh", token(next.refresh)).status).isEqualTo(401)
        assertThat(http.get("/users/me", next.access).status).isEqualTo(200)

        val otherFamily = session(http.post("/auth/refresh", token(second.refresh)))
        assertThat(http.get("/users/me", otherFamily.access).status).isEqualTo(200)
        assertThat(countWhere("revoked_at IS NOT NULL")).isEqualTo(count("refresh_token") - 1)
    }

    @Test
    fun `logout deletes the refresh token and does not blacklist the access token`() {
        val email = email()
        val first = session(http.post("/auth/signup", account(email, PASSWORD)))
        val second = session(http.post("/auth/login", account(email, PASSWORD)))

        val loggedOut = http.post("/auth/logout", token(first.refresh))
        assertThat(loggedOut.status).isEqualTo(204)
        assertThat(loggedOut.body).isEmpty()
        assertThat(http.post("/auth/refresh", token(first.refresh)).status).isEqualTo(401)
        assertThat(http.get("/users/me", first.access).status).isEqualTo(200)
        assertThat(http.post("/auth/logout", token(first.refresh)).status).isEqualTo(204)
        assertThat(http.post("/auth/logout", """{"refreshToken":"not-a-stored-token"}""").status).isEqualTo(204)

        val stillThere = session(http.post("/auth/refresh", token(second.refresh)))
        assertThat(http.get("/users/me", stillThere.access).status).isEqualTo(200)
        assertThat(http.post("/auth/logout", """{"refreshToken":""}""").status).isEqualTo(400)
    }

    @Test
    fun `protected endpoint requires a user access token`() {
        val missing = http.get("/users/me")
        assertThat(missing.status).isEqualTo(401)
        assertThat(missing.body).isEqualTo("""{"error":"Authentication is required"}""")
        assertThat(missing.setCookie).isNull()

        val garbage = http.get("/users/me", "not-a-jwt")
        assertThat(garbage.status).isEqualTo(401)
        assertThat(garbage.body).contains("Authentication is required")

        val created = session(http.post("/auth/signup", account(email(), PASSWORD)))
        val parts = created.access.split('.')
        val tampered = parts[2].replaceFirstChar { if (it == 'A') 'B' else 'A' }
        assertThat(http.get("/users/me", "${parts[0]}.${parts[1]}.$tampered").status).isEqualTo(401)

        val asAdmin = http.get("/users/me", "test-admin-token")
        assertThat(asAdmin.status).isEqualTo(401)
        assertThat(asAdmin.body).contains("Authentication is required")

        val adminWithUser = http.post("/admin/holidays/sync", token = created.access)
        assertThat(adminWithUser.status).isEqualTo(401)
        assertThat(adminWithUser.body).contains("Admin token")

        val admin = http.post("/admin/holidays/sync", token = "test-admin-token")
        assertThat(admin.status).isEqualTo(503)
    }

    @Test
    fun `public routes stay public and api docs stay off`() {
        assertThat(http.get("/ping").status).isEqualTo(200)
        assertThat(http.get("/actuator/health").status).isEqualTo(200)
        assertThat(http.get("/holidays?year=2026").status).isEqualTo(200)
        assertThat(http.post("/holidays/sync?year=2026").status).isEqualTo(404)
        assertThat(http.get("/v3/api-docs").status).isEqualTo(404)
        assertThat(http.get("/v3/api-docs.yaml").status).isEqualTo(404)
        assertThat(http.get("/docs").status).isEqualTo(404)
        assertThat(http.get("/docs/scalar.js").status).isEqualTo(404)
        assertThat(http.get("/swagger-ui.html").status).isEqualTo(404)
        assertThat(http.get("/swagger-ui/index.html").status).isEqualTo(404)
    }

    private fun account(
        email: String,
        password: String,
    ): String = """{"email":"$email","password":"$password"}"""

    private fun token(refresh: String): String = """{"refreshToken":"$refresh"}"""

    private fun email(): String = "user-${UUID.randomUUID()}@example.com"

    private fun session(result: HttpResult): Session {
        assertThat(result.status).isIn(200, 201)
        return Session(mapper.readTree(result.body))
    }

    private fun count(table: String): Long = jdbc.sql("SELECT COUNT(*) FROM $table").query(Long::class.java).single()

    private fun countWhere(where: String): Long =
        jdbc.sql("SELECT COUNT(*) FROM refresh_token WHERE $where").query(Long::class.java).single()

    private class Session(
        node: JsonNode,
    ) {
        val access: String = node.path("accessToken").asString()
        val refresh: String = node.path("refreshToken").asString()
    }

    private companion object {
        const val PASSWORD = "correct-horse"
    }
}
