package club.getagrip.dday.auth

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.test.context.ActiveProfiles
import tools.jackson.databind.json.JsonMapper

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("local")
class ApiDocsLocalProfileTest {
    @field:LocalServerPort
    var port: Int = 0

    private val http: AuthHttp by lazy { AuthHttp(port) }
    private val mapper = JsonMapper.builder().build()

    @Test
    fun `local profile serves swagger ui and the bearer scheme`() {
        val spec = http.get("/v3/api-docs")
        assertThat(spec.status).isEqualTo(200)
        val root = mapper.readTree(spec.body)
        val scheme = root.path("components").path("securitySchemes").path("bearer")
        assertThat(scheme.path("type").asString()).isEqualTo("http")
        assertThat(scheme.path("scheme").asString()).isEqualTo("bearer")
        assertThat(scheme.path("bearerFormat").asString()).isEqualTo("JWT")
        assertThat(
            root
                .path("paths")
                .path("/auth/signup")
                .path("post")
                .isObject,
        ).isTrue()
        assertThat(
            root
                .path("paths")
                .path("/auth/login")
                .path("post")
                .isObject,
        ).isTrue()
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
        val listDdays = root.path("paths").path("/ddays").path("get")
        assertThat(listDdays.path("security").toString()).contains("bearer")
        val parameters = listDdays.path("parameters")
        val names = (0 until parameters.size()).map { parameters.get(it).path("name").asString() }
        assertThat(names).withFailMessage("parameters were %s", parameters).contains("page", "size", "sort")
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

        val ui = http.get("/swagger-ui/index.html")
        assertThat(ui.status).isEqualTo(200)
        assertThat(ui.body).contains("swagger")
        assertThat(http.get("/swagger-ui/swagger-ui-bundle.js").status).isEqualTo(200)
        assertThat(http.get("/swagger-ui/swagger-ui.css").status).isEqualTo(200)
        assertThat(http.get("/swagger-ui.html").status).isIn(200, 302)
    }
}

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["API_DOCS_ENABLED=true"],
)
class ApiDocsEnvFlagTest {
    @field:LocalServerPort
    var port: Int = 0

    private val http: AuthHttp by lazy { AuthHttp(port) }

    @Test
    fun `API_DOCS_ENABLED turns the document on without the local profile`() {
        val spec = http.get("/v3/api-docs")
        assertThat(spec.status).isEqualTo(200)
        assertThat(spec.body).contains("\"/users/me\"")
        assertThat(http.get("/swagger-ui/index.html").status).isEqualTo(200)
    }
}
