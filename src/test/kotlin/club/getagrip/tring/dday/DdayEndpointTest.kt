package club.getagrip.tring.dday

import club.getagrip.tring.auth.AuthHttp
import club.getagrip.tring.auth.HttpResult
import club.getagrip.tring.auth.oauthLoginJson
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.jdbc.core.simple.JdbcClient
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DdayEndpointTest(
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
        jdbc.sql("DELETE FROM social_account").update()
        jdbc.sql("DELETE FROM app_user").update()
    }

    @Test
    fun `visibility and ordinary edits never overwrite each others fields`() {
        val user = signIn()
        val created = http.post("/ddays", body("Original", "2027-01-01"), user.access)
        assertThat(created.status).isEqualTo(201)
        val id = mapper.readTree(created.body).path("id").asString()
        val gate = CountDownLatch(1)
        val hide =
            CompletableFuture.supplyAsync {
                gate.await(10, TimeUnit.SECONDS)
                http.patch("/ddays/$id/hide", token = user.access)
            }
        val edit =
            CompletableFuture.supplyAsync {
                gate.await(10, TimeUnit.SECONDS)
                http.patch(
                    "/ddays/$id",
                    """{"name":"Changed","date":"2027-01-02","recurrence":{"frequency":"MONTHLY","dayOfMonth":2}}""",
                    user.access,
                )
            }
        gate.countDown()
        assertThat(hide.get(10, TimeUnit.SECONDS).status).isEqualTo(204)
        assertThat(edit.get(10, TimeUnit.SECONDS).status).isEqualTo(200)
        val detail = mapper.readTree(http.get("/ddays/$id", user.access).body)
        assertThat(detail.path("hidden").asBoolean()).isTrue()
        assertThat(detail.path("name").asString()).isEqualTo("Changed")
        assertThat(detail.path("date").asString()).isEqualTo("2027-01-02")
        assertThat(detail.path("recurrence").path("dayOfMonth").asInt()).isEqualTo(2)

        assertThat(http.patch("/ddays/$id/show", token = user.access).status).isEqualTo(204)
        val shown = mapper.readTree(http.get("/ddays/$id", user.access).body)
        assertThat(shown.path("hidden").asBoolean()).isFalse()
        assertThat(shown.path("recurrence")).isEqualTo(detail.path("recurrence"))
        assertThat(shown.path("name")).isEqualTo(detail.path("name"))
    }

    @Test
    fun `creates lists gets updates and deletes the callers ddays`() {
        val user = signIn()
        assertEmptyPage(http.get("/ddays", user.access).body)

        val ignoredId = UUID.randomUUID()
        val created =
            http.post(
                "/ddays",
                """{"id":"$ignoredId","name":"  설날  ","date":"2026-02-17"}""",
                user.access,
            )
        assertThat(created.status).isEqualTo(201)
        val item = mapper.readTree(created.body)
        val id = UUID.fromString(item.path("id").asString())
        assertThat(id).isNotEqualTo(ignoredId)
        assertThat(item.path("name").asString()).isEqualTo("설날")
        assertThat(item.path("date").asString()).isEqualTo("2026-02-17")
        assertThat(item.has("userId")).isFalse()
        val createdAt = Instant.parse(item.path("createdAt").asString())
        assertThat(Instant.parse(item.path("updatedAt").asString())).isEqualTo(createdAt)
        assertThat(ownerOf(id)).isEqualTo(user.id)
        assertThat(storedDate(id)).isEqualTo(LocalDate.parse("2026-02-17"))

        val later = http.post("/ddays", body("Trip", "2026-12-25"), user.access)
        val earlier = http.post("/ddays", body("a".repeat(100), "2026-01-01"), user.access)
        assertThat(later.status).isEqualTo(201)
        assertThat(earlier.status).isEqualTo(201)

        val listed = mapper.readTree(http.get("/ddays", user.access).body)
        assertThat(dates(listed)).containsExactly("2026-01-01", "2026-02-17", "2026-12-25")
        assertThat(listed.path("content")).hasSize(3)
        assertThat(listed.path("page").asInt()).isEqualTo(0)
        assertThat(listed.path("size").asInt()).isEqualTo(20)
        assertThat(listed.path("totalElements").asInt()).isEqualTo(3)
        assertThat(listed.path("totalPages").asInt()).isEqualTo(1)
        assertThat(listed.path("hasNext").asBoolean()).isFalse()
        assertThat(listed.path("content").get(0).has("userId")).isFalse()

        val loaded = http.get("/ddays/$id", user.access)
        assertThat(loaded.status).isEqualTo(200)
        assertThat(mapper.readTree(loaded.body).path("name").asString()).isEqualTo("설날")

        val replaced = http.put("/ddays/$id", body("  Homecoming  ", "2027-01-02"), user.access)
        assertThat(replaced.status).isEqualTo(200)
        val afterPut = mapper.readTree(replaced.body)
        assertThat(afterPut.path("name").asString()).isEqualTo("Homecoming")
        assertThat(afterPut.path("date").asString()).isEqualTo("2027-01-02")
        assertThat(Instant.parse(afterPut.path("createdAt").asString())).isEqualTo(createdAt)
        assertThat(Instant.parse(afterPut.path("updatedAt").asString())).isAfterOrEqualTo(createdAt)

        val patched = http.patch("/ddays/$id", body("Home", "2027-03-03"), user.access)
        assertThat(patched.status).isEqualTo(200)
        assertThat(mapper.readTree(patched.body).path("name").asString()).isEqualTo("Home")
        assertThat(mapper.readTree(patched.body).path("date").asString()).isEqualTo("2027-03-03")
        assertThat(dates(mapper.readTree(http.get("/ddays", user.access).body)))
            .containsExactly("2026-01-01", "2026-12-25", "2027-03-03")

        val deleted = http.delete("/ddays/$id", user.access)
        assertThat(deleted.status).isEqualTo(204)
        assertThat(deleted.body).isEmpty()
        assertThat(http.get("/ddays/$id", user.access).status).isEqualTo(404)
        assertThat(dates(mapper.readTree(http.get("/ddays", user.access).body)))
            .containsExactly("2026-01-01", "2026-12-25")
    }

    @Test
    fun `another users id is hidden the same way as a missing id`() {
        val owner = signIn()
        val other = signIn()
        val created = mapper.readTree(http.post("/ddays", body("Secret", "2026-05-05"), owner.access).body)
        val id = created.path("id").asString()
        val missing = UUID.randomUUID()

        assertEmptyPage(http.get("/ddays", other.access).body)
        assertThat(dates(mapper.readTree(http.get("/ddays", owner.access).body))).containsExactly("2026-05-05")

        val hidden = http.get("/ddays/$id", other.access)
        val absent = http.get("/ddays/$missing", owner.access)
        assertThat(hidden.status).isEqualTo(404)
        assertThat(absent.status).isEqualTo(404)
        assertThat(mapper.readTree(hidden.body).path("error").asString()).isEqualTo("D-Day was not found")
        assertThat(mapper.readTree(hidden.body).path("code").asString()).isEqualTo("DDAY_NOT_FOUND")
        assertThat(hidden.body).isEqualTo(absent.body)

        assertThat(http.put("/ddays/$id", body("Stolen", "2026-06-06"), other.access).body).isEqualTo(hidden.body)
        assertThat(http.patch("/ddays/$id", body("Stolen", "2026-06-06"), other.access).status).isEqualTo(404)
        assertThat(http.delete("/ddays/$id", other.access).status).isEqualTo(404)
        assertThat(http.put("/ddays/$missing", body("Nope", "2026-06-06"), owner.access).status).isEqualTo(404)
        assertThat(http.delete("/ddays/$missing", owner.access).status).isEqualTo(404)

        val stillThere = mapper.readTree(http.get("/ddays/$id", owner.access).body)
        assertThat(stillThere.path("name").asString()).isEqualTo("Secret")
        assertThat(stillThere.path("date").asString()).isEqualTo("2026-05-05")
        assertThat(ownerOf(UUID.fromString(id))).isEqualTo(owner.id)
    }

    @Test
    fun `invalid names and dates are rejected`() {
        val user = signIn()
        val padded = " ${"가".repeat(DDAY_NAME_MAX)} "
        val accepted = http.post("/ddays", body(padded, "2026-04-04"), user.access)
        assertThat(accepted.status).isEqualTo(201)
        assertThat(mapper.readTree(accepted.body).path("name").asString()).isEqualTo("가".repeat(DDAY_NAME_MAX))

        assertError(http.post("/ddays", """{"date":"2026-01-01"}""", user.access), "name is required")
        assertError(http.post("/ddays", body("   ", "2026-01-01"), user.access), "name is required")
        assertError(
            http.post("/ddays", body("a".repeat(DDAY_NAME_MAX + 1), "2026-01-01"), user.access),
            "name must be at most 100 characters",
        )
        assertError(http.post("/ddays", """{"name":"Trip"}""", user.access), "date is required")
        val nulls = http.post("/ddays", """{"name":null,"date":null}""", user.access)
        assertThat(nulls.status).isEqualTo(400)
        assertThat(errorOf(nulls.body)).contains("name is required").contains("date is required")
        assertError(http.post("/ddays", """{"name":"Trip","date":null}""", user.access), "date is required")
        assertError(http.post("/ddays", """{"name":"Trip","date":"2026-02-31"}""", user.access), "Request body is invalid")
        assertError(http.post("/ddays", """{"name":"Trip","date":"not-a-date"}""", user.access), "Request body is invalid")
        assertError(http.post("/ddays", "{", user.access), "Request body is invalid")

        val both = http.post("/ddays", "{}", user.access)
        assertThat(both.status).isEqualTo(400)
        assertThat(errorOf(both.body)).contains("name is required").contains("date is required")

        val id = UUID.fromString(mapper.readTree(accepted.body).path("id").asString())
        assertError(http.put("/ddays/$id", body(" ", "2026-01-01"), user.access), "name is required")
        assertError(http.patch("/ddays/$id", """{"name":"Trip","date":"nope"}""", user.access), "Request body is invalid")
        assertError(http.get("/ddays/not-a-uuid", user.access), "id is invalid")
        assertThat(mapper.readTree(http.get("/ddays/$id", user.access).body).path("name").asString())
            .isEqualTo("가".repeat(DDAY_NAME_MAX))
        assertThat(count("dday")).isEqualTo(1)
    }

    @Test
    fun `ddays require an access token`() {
        val user = signIn()
        val created = http.post("/ddays", body("Trip", "2026-01-01"), user.access)
        val id = mapper.readTree(created.body).path("id").asString()

        val missing = http.get("/ddays")
        assertThat(missing.status).isEqualTo(401)
        assertThat(mapper.readTree(missing.body).path("error").asString()).isEqualTo("Authentication is required")
        assertThat(mapper.readTree(missing.body).path("code").asString()).isEqualTo("AUTHENTICATION_REQUIRED")
        val paged = http.get("/ddays?page=0&size=10&sort=name,desc")
        assertThat(paged.status).isEqualTo(401)
        assertThat(mapper.readTree(paged.body).path("error").asString()).isEqualTo("Authentication is required")
        assertThat(http.get("/ddays?page=0&size=10&sort=date,asc", "not-a-jwt").status).isEqualTo(401)
        assertThat(http.post("/ddays", body("Trip", "2026-01-01")).status).isEqualTo(401)
        assertThat(http.get("/ddays/$id").status).isEqualTo(401)
        assertThat(http.put("/ddays/$id", body("Trip", "2026-01-02")).status).isEqualTo(401)
        assertThat(http.patch("/ddays/$id", body("Trip", "2026-01-02")).status).isEqualTo(401)
        assertThat(http.delete("/ddays/$id").status).isEqualTo(401)
        assertThat(http.get("/ddays", "not-a-jwt").status).isEqualTo(401)
        assertThat(http.get("/ddays/$id", user.access).status).isEqualTo(200)
        assertThat(count("dday")).isEqualTo(1)
    }

    private fun assertError(
        result: HttpResult,
        message: String,
    ) {
        assertThat(result.status).isEqualTo(400)
        assertThat(errorOf(result.body)).isEqualTo(message)
    }

    private fun errorOf(body: String): String = mapper.readTree(body).path("error").asString()

    private fun dates(page: JsonNode): List<String> {
        val content = page.path("content")
        return (0 until content.size()).map { index -> content.get(index).path("date").asString() }
    }

    private fun assertEmptyPage(body: String) {
        val page = mapper.readTree(body)
        assertThat(page.path("content").size()).isEqualTo(0)
        assertThat(page.path("page").asInt()).isEqualTo(0)
        assertThat(page.path("size").asInt()).isEqualTo(20)
        assertThat(page.path("totalElements").asInt()).isEqualTo(0)
        assertThat(page.path("totalPages").asInt()).isEqualTo(0)
        assertThat(page.path("hasNext").asBoolean()).isFalse()
    }

    private fun body(
        name: String,
        date: String,
    ): String = """{"name":${mapper.writeValueAsString(name)},"date":"$date"}"""

    private fun signIn(): Session {
        val subject = UUID.randomUUID().toString()
        val result = http.post("/auth/oauth/google", oauthLoginJson(subject, "$subject@example.com"))
        assertThat(result.status).isEqualTo(200)
        val node = mapper.readTree(result.body)
        return Session(
            access = node.path("accessToken").asString(),
            id = UUID.fromString(node.path("user").path("id").asString()),
        )
    }

    private fun ownerOf(id: UUID): UUID =
        jdbc
            .sql("SELECT user_id FROM dday WHERE id = :id")
            .param("id", id)
            .query(UUID::class.java)
            .single()

    private fun storedDate(id: UUID): LocalDate =
        jdbc
            .sql("SELECT target_date FROM dday WHERE id = :id")
            .param("id", id)
            .query(LocalDate::class.java)
            .single()

    private fun count(table: String): Long = jdbc.sql("SELECT COUNT(*) FROM $table").query(Long::class.java).single()

    private data class Session(
        val access: String,
        val id: UUID,
    )
}
