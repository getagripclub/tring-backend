package club.getagrip.tring.auth

import club.getagrip.tring.TringApplication
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowable
import org.junit.jupiter.api.Test
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.test.context.ActiveProfiles
import tools.jackson.databind.json.JsonMapper
import java.util.Base64

private const val DOCS_USER = "docs-admin"
private const val DOCS_PASSWORD = "docs-password"

private fun docsBasic(
    username: String,
    password: String,
): String {
    val token = Base64.getEncoder().encodeToString("$username:$password".toByteArray(Charsets.UTF_8))
    return "Basic $token"
}

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "API_DOCS_USERNAME=docs-admin",
        "API_DOCS_PASSWORD=docs-password",
    ],
)
@ActiveProfiles("local")
class ApiDocsLocalProfileTest {
    @field:LocalServerPort
    var port: Int = 0

    private val http: AuthHttp by lazy { AuthHttp(port) }
    private val mapper = JsonMapper.builder().build()

    @Test
    fun `local profile serves scalar and the bearer scheme`() {
        val spec = http.getAuthorized("/v3/api-docs", docsBasic(DOCS_USER, DOCS_PASSWORD))
        assertThat(spec.status).isEqualTo(200)
        val root = mapper.readTree(spec.body)
        assertThat(root.path("info").path("title").asString()).isEqualTo("Tring")
        val scheme = root.path("components").path("securitySchemes").path("bearer")
        assertThat(scheme.path("type").asString()).isEqualTo("http")
        assertThat(scheme.path("scheme").asString()).isEqualTo("bearer")
        assertThat(scheme.path("bearerFormat").asString()).isEqualTo("JWT")
        val paths = root.path("paths")
        val expectedMethods =
            mapOf(
                "/ping" to setOf("get"),
                "/auth/oauth/{provider}" to setOf("post"),
                "/auth/refresh" to setOf("post"),
                "/auth/logout" to setOf("post"),
                "/user" to setOf("get", "delete"),
                "/users/me" to setOf("get"),
                "/devices/push-subscription" to setOf("put", "delete"),
                "/notifications" to setOf("get"),
                "/ddays" to setOf("get", "post"),
                "/ddays/{id}" to setOf("get", "put", "patch", "delete"),
                "/ddays/{id}/hide" to setOf("patch"),
                "/ddays/{id}/show" to setOf("patch"),
                "/dday-tags" to setOf("get", "post"),
                "/dday-tags/{id}" to setOf("patch", "delete"),
                "/ddays/{id}/tags" to setOf("get", "put"),
                "/holidays" to setOf("get"),
                "/admin/holidays/sync" to setOf("post"),
                "/admin/system/status" to setOf("get"),
                "/schedules" to setOf("get"),
            )
        assertThat(paths.size()).isEqualTo(expectedMethods.size)
        for ((path, methods) in expectedMethods) {
            val item = paths.path(path)
            assertThat(item.isObject).describedAs(path).isTrue()
            assertThat(item.size()).describedAs(path).isEqualTo(methods.size)
            for (method in methods) {
                assertThat(item.path(method).isObject).describedAs("$method $path").isTrue()
            }
        }
        val notifications = paths.path("/notifications").path("get")
        assertThat(notifications.path("security").toString()).contains("bearer")
        assertThat(notifications.path("responses").has("200")).isTrue()
        val moduleStatus = paths.path("/admin/system/status").path("get")
        assertThat(moduleStatus.path("security").toString()).contains("bearer")
        assertThat(moduleStatus.path("description").asString()).contains("ADMIN_API_TOKEN")
        assertThat(moduleStatus.path("responses").has("200")).isTrue()
        for (method in listOf("put", "delete")) {
            val operation = paths.path("/devices/push-subscription").path(method)
            assertThat(operation.path("security").toString()).contains("bearer")
            assertThat(operation.path("responses").has("204")).isTrue()
        }
        assertThat(
            paths
                .path("/user")
                .path("delete")
                .path("security")
                .toString(),
        ).contains("bearer")
        assertThat(
            paths
                .path("/user")
                .path("delete")
                .path("responses")
                .has("204"),
        ).isTrue()
        assertThat(
            paths
                .path("/user")
                .path("delete")
                .path("responses")
                .path("204")
                .path("headers")
                .path("X-OAuth-Revocation-Status")
                .path("schema")
                .path("enum")
                .toString(),
        ).contains("revoked", "manual_action_required", "client_action_required", "not_attempted")
        assertThat(
            paths
                .path("/users/me")
                .path("get")
                .path("deprecated")
                .asBoolean(),
        ).isTrue()
        assertThat(
            paths
                .path("/user")
                .path("get")
                .path("deprecated")
                .asBoolean(),
        ).isFalse()
        assertThat(
            paths
                .path("/user")
                .path("get")
                .path("security")
                .toString(),
        ).contains("bearer")
        val oauth = root.path("paths").path("/auth/oauth/{provider}").path("post")
        assertThat(oauth.isObject).isTrue()
        assertThat(oauth.path("description").asString()).contains("id_token").contains("access_token")
        assertThat(root.path("paths").path("/auth/signup").isObject).isFalse()
        assertThat(root.path("paths").path("/auth/login").isObject).isFalse()
        assertThat(
            root
                .path("paths")
                .path("/auth/refresh")
                .path("post")
                .isObject,
        ).isTrue()
        assertThat(
            root
                .path("paths")
                .path("/auth/logout")
                .path("post")
                .isObject,
        ).isTrue()
        assertThat(
            root
                .path("paths")
                .path("/users/me")
                .path("get")
                .path("security")
                .toString(),
        ).contains("bearer")
        for (action in listOf("hide", "show")) {
            val operation = paths.path("/ddays/{id}/$action").path("patch")
            assertThat(operation.path("security").toString()).contains("bearer")
            assertThat(operation.path("responses").has("204")).isTrue()
            assertThat(operation.has("requestBody")).isFalse()
        }
        for ((path, methods) in mapOf(
            "/dday-tags" to listOf("get", "post"),
            "/dday-tags/{id}" to listOf("patch", "delete"),
            "/ddays/{id}/tags" to listOf("get", "put"),
        )) {
            for (method in methods) {
                val operation = paths.path(path).path(method)
                assertThat(operation.isObject).isTrue()
                assertThat(operation.path("security").toString()).contains("bearer")
            }
        }
        val listDdays = root.path("paths").path("/ddays").path("get")
        assertThat(listDdays.path("security").toString()).contains("bearer")
        val parameters = listDdays.path("parameters")
        val names = (0 until parameters.size()).map { parameters.get(it).path("name").asString() }
        assertThat(names).withFailMessage("parameters were %s", parameters).contains("page", "size", "sort", "visibility", "tagId")
        val described = (0 until parameters.size()).joinToString(" ") { parameters.get(it).toString() }
        assertThat(described)
            .contains("createdAt")
            .contains("updatedAt")
            .contains("date")
            .contains("name")
        assertThat(listDdays.path("description").asString()).contains("capped at 100")
        assertThat(
            root
                .path("paths")
                .path("/ddays")
                .path("post")
                .path("security")
                .toString(),
        ).contains("bearer")
        assertThat(
            root
                .path("paths")
                .path("/ddays/{id}")
                .path("get")
                .path("security")
                .toString(),
        ).contains("bearer")
        assertThat(
            root
                .path("paths")
                .path("/ddays/{id}")
                .path("put")
                .path("security")
                .toString(),
        ).contains("bearer")
        assertThat(
            root
                .path("paths")
                .path("/ddays/{id}")
                .path("patch")
                .path("security")
                .toString(),
        ).contains("bearer")
        assertThat(
            root
                .path("paths")
                .path("/ddays/{id}")
                .path("delete")
                .path("security")
                .toString(),
        ).contains("bearer")
        assertThat(
            root
                .path("paths")
                .path("/schedules")
                .path("get")
                .path("security")
                .toString(),
        ).contains("bearer")
        assertThat(
            root
                .path("paths")
                .path("/schedules")
                .path("get")
                .path("parameters")
                .toString(),
        ).contains("year")
        assertThat(
            root
                .path("paths")
                .path("/schedules")
                .path("get")
                .path("parameters")
                .toString(),
        ).contains("month")
        assertThat(
            root
                .path("paths")
                .path("/admin/holidays/sync")
                .path("post")
                .path("security")
                .toString(),
        ).contains("bearer")
        assertThat(
            root
                .path("paths")
                .path("/holidays")
                .path("get")
                .has("security"),
        ).isFalse()

        val ui = http.getAuthorized("/docs", docsBasic(DOCS_USER, DOCS_PASSWORD))
        assertThat(ui.status).isEqualTo(200)
        assertThat(ui.body).contains("scalar.js")
        assertThat(ui.body).contains("/v3/api-docs")
        assertThat(ui.body).doesNotContain(DOCS_PASSWORD)
        assertThat(ui.body).doesNotContain("cdn.jsdelivr.net")
        assertThat(ui.body).doesNotContain("unpkg.com")
        assertThat(ui.body).doesNotContain("registry.scalar.com")
        assertThat(ui.body).doesNotContain("fonts.googleapis.com")
        val bundle = http.getAuthorized("/docs/scalar.js", docsBasic(DOCS_USER, DOCS_PASSWORD))
        assertThat(bundle.status).isEqualTo(200)
        assertThat(bundle.body.length).isGreaterThan(1000)
        assertThat(http.get("/swagger-ui.html").status).isEqualTo(404)
        assertThat(http.get("/swagger-ui/index.html").status).isEqualTo(404)
        assertThat(http.get("/docs").status).isEqualTo(401)
    }
}

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "API_DOCS_ENABLED=true",
        "API_DOCS_USERNAME=docs-admin",
        "API_DOCS_PASSWORD=docs-password",
    ],
)
class ApiDocsEnvFlagTest {
    @field:LocalServerPort
    var port: Int = 0

    private val http: AuthHttp by lazy { AuthHttp(port) }
    private val mapper = JsonMapper.builder().build()

    @Test
    fun `API_DOCS_ENABLED serves scalar behind basic auth without the local profile`() {
        val anonymousDocs = http.get("/docs")
        assertThat(anonymousDocs.status).isEqualTo(401)
        assertThat(anonymousDocs.wwwAuthenticate).contains("Basic")
        assertThat(anonymousDocs.body).contains("Authentication is required")
        assertThat(http.get("/docs/scalar.js").status).isEqualTo(401)
        assertThat(http.get("/v3/api-docs").status).isEqualTo(401)
        assertThat(http.get("/v3/api-docs.yaml").status).isEqualTo(401)

        val wrongPassword = http.getAuthorized("/docs", docsBasic(DOCS_USER, "wrong-password"))
        assertThat(wrongPassword.status).isEqualTo(401)
        assertThat(wrongPassword.wwwAuthenticate).contains("Basic")
        val wrongUser = http.getAuthorized("/v3/api-docs", docsBasic("someone-else", DOCS_PASSWORD))
        assertThat(wrongUser.status).isEqualTo(401)

        val spec = http.getAuthorized("/v3/api-docs", docsBasic(DOCS_USER, DOCS_PASSWORD))
        assertThat(spec.status).isEqualTo(200)
        assertThat(spec.body).contains("\"/users/me\"")
        assertThat(spec.body).contains("\"bearer\"")
        assertThat(spec.body).doesNotContain(DOCS_PASSWORD)
        val yaml = http.getAuthorized("/v3/api-docs.yaml", docsBasic(DOCS_USER, DOCS_PASSWORD))
        assertThat(yaml.status).isEqualTo(200)
        assertThat(yaml.body).contains("/users/me")

        val ui = http.getAuthorized("/docs", docsBasic(DOCS_USER, DOCS_PASSWORD))
        assertThat(ui.status).isEqualTo(200)
        assertThat(ui.body).contains("scalar.js")
        assertThat(ui.body).contains("/v3/api-docs")
        assertThat(ui.body).doesNotContain(DOCS_PASSWORD)
        assertThat(ui.body).doesNotContain("cdn.jsdelivr.net")
        assertThat(ui.body).doesNotContain("registry.scalar.com")
        val bundle = http.getAuthorized("/docs/scalar.js", docsBasic(DOCS_USER, DOCS_PASSWORD))
        assertThat(bundle.status).isEqualTo(200)
        assertThat(bundle.body.length).isGreaterThan(1000)

        assertThat(http.get("/swagger-ui.html").status).isEqualTo(404)
        assertThat(http.get("/swagger-ui/index.html").status).isEqualTo(404)
        assertThat(http.get("/webjars/scalar/scalar.js").status).isIn(401, 404)

        assertThat(http.get("/ping").status).isEqualTo(200)
        assertThat(http.get("/users/me").status).isEqualTo(401)
        assertThat(http.getAuthorized("/users/me", docsBasic(DOCS_USER, DOCS_PASSWORD)).status).isEqualTo(401)

        val created = http.post("/auth/oauth/google", oauthLoginJson("docs-user", "docs-user@example.com"))
        assertThat(created.status).isEqualTo(200)
        val accessToken = mapper.readTree(created.body).path("accessToken").asString()
        assertThat(http.get("/users/me", accessToken).status).isEqualTo(200)
        assertThat(http.get("/users/me", DOCS_PASSWORD).status).isEqualTo(401)
    }
}

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("local")
class ApiDocsLocalWithoutCredentialsTest {
    @field:LocalServerPort
    var port: Int = 0

    private val http: AuthHttp by lazy { AuthHttp(port) }

    @Test
    fun `local profile without credentials keeps docs off`() {
        assertThat(http.get("/ping").status).isEqualTo(200)
        assertThat(http.get("/docs").status).isEqualTo(404)
        assertThat(http.get("/docs/scalar.js").status).isEqualTo(404)
        assertThat(http.get("/v3/api-docs").status).isEqualTo(404)
        assertThat(http.get("/v3/api-docs.yaml").status).isEqualTo(404)
    }
}

class ApiDocsMissingCredentialsTest {
    @Test
    fun `enabled docs without credentials refuse to start outside local`() {
        assertDocsRefuseToStart("API_DOCS_ENABLED=true")
    }

    @Test
    fun `username without a password refuses to start outside local`() {
        assertDocsRefuseToStart(
            "API_DOCS_ENABLED=true",
            "API_DOCS_USERNAME=$DOCS_USER",
        )
    }

    @Test
    fun `password longer than bcrypt can store refuses to start`() {
        assertDocsRefuseToStart(
            "API_DOCS_ENABLED=true",
            "API_DOCS_USERNAME=$DOCS_USER",
            "API_DOCS_PASSWORD=${"a".repeat(73)}",
        )
    }

    private fun assertDocsRefuseToStart(vararg properties: String) {
        var started: ConfigurableApplicationContext? = null
        val thrown =
            try {
                catchThrowable {
                    started =
                        SpringApplicationBuilder(TringApplication::class.java)
                            .properties(*properties)
                            .run()
                }
            } finally {
                started?.close()
            }
        assertThat(thrown).isNotNull
        val messages = mutableListOf<String>()
        var current = thrown
        while (current != null) {
            messages.add(current.message ?: "")
            current = current.cause
        }
        assertThat(messages.joinToString("\n")).contains("API_DOCS_PASSWORD")
    }
}
