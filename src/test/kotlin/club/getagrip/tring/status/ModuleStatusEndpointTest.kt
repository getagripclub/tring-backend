package club.getagrip.tring.status

import club.getagrip.tring.auth.AccessTokens
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.jdbc.core.simple.JdbcClient
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.UUID

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "tring.admin.token=status-admin-test-token",
        "tring.mail.enabled=true",
        "tring.mail.host=invalid/secret-host",
        "tring.mail.username=sentinel-private-mail-user",
        "tring.mail.password=sentinel-private-mail-password",
        "TRING_DISCORD_ERROR_WEBHOOK_URL=sentinel-private-webhook",
        "management.endpoint.health.show-details=never",
        "management.endpoint.health.show-components=never",
        "management.endpoint.health.probes.enabled=true",
        "management.endpoint.health.group.liveness.include=livenessState",
        "management.endpoint.health.group.readiness.include=readinessState,db",
        "management.endpoint.health.group.optional.include=optionalModules",
        "management.endpoint.health.group.optional.status.order=DOWN,OUT_OF_SERVICE,DEGRADED,UNKNOWN,UP",
        "management.endpoint.health.group.optional.status.http-mapping.degraded=200",
    ],
)
class ModuleStatusEndpointTest(
    @Autowired private val accessTokens: AccessTokens,
    @Autowired private val registry: ModuleStatusRegistry,
    @Autowired private val jdbc: JdbcClient,
) {
    @field:LocalServerPort var port = 0
    private val client = HttpClient.newHttpClient()
    private val mapper = JsonMapper.builder().build()

    @Test
    fun `optional failures do not block health and only administrator sees detail`() {
        for (path in listOf("/actuator/health", "/actuator/health/liveness", "/actuator/health/readiness")) {
            val response = get(path)
            assertThat(response.statusCode()).isEqualTo(200)
            assertThat(mapper.readTree(response.body()).path("status").asString()).isEqualTo("UP")
            assertThat(response.body()).doesNotContain("components", "details", "sentinel-private")
        }
        val optional = get("/actuator/health/optional")
        assertThat(optional.statusCode()).isEqualTo(200)
        assertThat(mapper.readTree(optional.body()).path("status").asString()).isEqualTo("DEGRADED")
        assertThat(optional.body()).doesNotContain("EMAIL", "DISCORD", "components", "details")
        assertThat(get("/admin/system/status").statusCode()).isEqualTo(401)
        val jwt = accessTokens.issue(UUID.randomUUID(), UUID.randomUUID())
        assertThat(get("/admin/system/status", jwt).statusCode()).isEqualTo(401)
        val admin = get("/admin/system/status", "status-admin-test-token")
        assertThat(admin.statusCode()).isEqualTo(200)
        assertThat(admin.body()).doesNotContain("sentinel-private", "status-admin-test-token", "invalid/secret-host")
        val root = mapper.readTree(admin.body())
        assertThat(root.path("instanceId").asString()).isNotBlank()
        assertThat(root.path("modules").size()).isEqualTo(ModuleId.entries.size)
        assertThat(state(ModuleId.EMAIL).configuration).isEqualTo(ConfigurationState.MISSING)
        assertThat(state(ModuleId.DISCORD).configuration).isEqualTo(ConfigurationState.INVALID)
        assertThat(state(ModuleId.FCM).configuration).isEqualTo(ConfigurationState.DISABLED)
        assertThat(state(ModuleId.DATABASE).runtime).isEqualTo(RuntimeState.UP)
        assertThat(state(ModuleId.JWT).configuration).isEqualTo(ConfigurationState.VALID)
    }

    @Test
    fun `ordinary login rejection is not an outage and genuine failures recover with history`() {
        assertThat(login("invalid-test").statusCode()).isEqualTo(401)
        assertThat(state(ModuleId.GOOGLE_LOGIN).runtime).isEqualTo(RuntimeState.UNKNOWN)
        assertThat(login("unavailable-test").statusCode()).isEqualTo(503)
        assertThat(state(ModuleId.GOOGLE_LOGIN).runtime).isEqualTo(RuntimeState.DOWN)
        assertThat(login("unavailable-again").statusCode()).isEqualTo(503)
        assertThat(login("invalid-after-outage").statusCode()).isEqualTo(401)
        assertThat(state(ModuleId.GOOGLE_LOGIN).runtime).isEqualTo(RuntimeState.DOWN)
        assertThat(login("status-${UUID.randomUUID()}|status@example.test|Status").statusCode()).isEqualTo(200)
        assertThat(state(ModuleId.GOOGLE_LOGIN).runtime).isEqualTo(RuntimeState.UP)
        assertThat(state(ModuleId.GOOGLE_LOGIN).lastSuccessAt).isNotNull()
        awaitCount("MODULE_GOOGLE_LOGIN_UNAVAILABLE", 1)
        awaitCount("MODULE_GOOGLE_LOGIN_RECOVERED", 1)
        awaitCount("MODULE_DISCORD_UNAVAILABLE", 1)
    }

    private fun state(module: ModuleId) = registry.snapshot().modules.single { it.module == module }

    private fun awaitCount(
        kind: String,
        expected: Long,
    ) {
        fun count() =
            jdbc
                .sql("SELECT count(*) FROM admin_alert WHERE kind = :kind AND finished_at IS NOT NULL")
                .param("kind", kind)
                .query(Long::class.java)
                .single()
        val deadline = System.nanoTime() + 5_000_000_000
        while (count() < expected && System.nanoTime() < deadline) Thread.sleep(20)
        assertThat(count()).isEqualTo(expected)
    }

    private fun get(
        path: String,
        token: String? = null,
    ): HttpResponse<String> {
        val request = HttpRequest.newBuilder(URI.create("http://localhost:$port$path"))
        token?.let { request.header("Authorization", "Bearer $it") }
        return client.send(request.GET().build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun login(token: String): HttpResponse<String> {
        val request =
            HttpRequest
                .newBuilder(URI.create("http://localhost:$port/auth/oauth/google"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(mapOf("token" to token))))
                .build()
        return client.send(request, HttpResponse.BodyHandlers.ofString())
    }
}
