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
import java.time.ZoneOffset
import java.util.UUID

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DdayPagingTest(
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
    fun `pages through the callers ddays and caps the page size`() {
        val user = signIn()
        val other = signIn()
        repeat(25) { index ->
            insert(
                userId = user.id,
                id = uuid(index + 1),
                name = "item-%02d".format(index),
                date = LocalDate.of(2026, 1, 1).plusDays(index.toLong()).toString(),
                createdAt = 1_000L + index,
                updatedAt = 5_000L + index,
            )
        }
        insert(other.id, uuid(100), "other-only", "2026-01-10", 1, 1)

        val first = page(http.get("/ddays?page=0&size=10", user.access))
        assertThat(names(first)).containsExactlyElementsOf((0..9).map { "item-%02d".format(it) })
        assertThat(first.path("page").asInt()).isEqualTo(0)
        assertThat(first.path("size").asInt()).isEqualTo(10)
        assertThat(first.path("totalElements").asInt()).isEqualTo(25)
        assertThat(first.path("totalPages").asInt()).isEqualTo(3)
        assertThat(first.path("hasNext").asBoolean()).isTrue()
        assertThat(first.path("content").get(0).has("userId")).isFalse()
        assertThat(
            first
                .path("content")
                .get(0)
                .path("date")
                .asString(),
        ).isEqualTo("2026-01-01")

        val middle = page(http.get("/ddays?page=1&size=10", user.access))
        assertThat(names(middle)).containsExactlyElementsOf((10..19).map { "item-%02d".format(it) })
        assertThat(middle.path("hasNext").asBoolean()).isTrue()

        val last = page(http.get("/ddays?page=2&size=10", user.access))
        assertThat(names(last)).containsExactly("item-20", "item-21", "item-22", "item-23", "item-24")
        assertThat(last.path("hasNext").asBoolean()).isFalse()
        assertThat(last.path("totalElements").asInt()).isEqualTo(25)

        val past = page(http.get("/ddays?page=3&size=10", user.access))
        assertThat(names(past)).isEmpty()
        assertThat(past.path("page").asInt()).isEqualTo(3)
        assertThat(past.path("totalPages").asInt()).isEqualTo(3)
        assertThat(past.path("hasNext").asBoolean()).isFalse()
        assertThat(past.path("totalElements").asInt()).isEqualTo(25)

        val defaults = page(http.get("/ddays", user.access))
        assertThat(defaults.path("size").asInt()).isEqualTo(20)
        assertThat(defaults.path("totalPages").asInt()).isEqualTo(2)
        assertThat(defaults.path("hasNext").asBoolean()).isTrue()
        assertThat(names(defaults)).hasSize(20)
        assertThat(names(defaults).first()).isEqualTo("item-00")
        assertThat(names(defaults).last()).isEqualTo("item-19")

        val second = page(http.get("/ddays?page=1", user.access))
        assertThat(names(second)).containsExactly("item-20", "item-21", "item-22", "item-23", "item-24")
        assertThat(second.path("size").asInt()).isEqualTo(20)
        assertThat(second.path("hasNext").asBoolean()).isFalse()

        val only = page(http.get("/ddays?page=24&size=1", user.access))
        assertThat(names(only)).containsExactly("item-24")
        assertThat(only.path("hasNext").asBoolean()).isFalse()
        assertThat(only.path("totalPages").asInt()).isEqualTo(25)

        val afterLast = page(http.get("/ddays?page=25&size=1", user.access))
        assertThat(names(afterLast)).isEmpty()
        assertThat(afterLast.path("totalPages").asInt()).isEqualTo(25)
        assertThat(afterLast.path("hasNext").asBoolean()).isFalse()

        val capped = page(http.get("/ddays?size=101", user.access))
        assertThat(capped.path("size").asInt()).isEqualTo(100)
        assertThat(names(capped)).hasSize(25)
        assertThat(capped.path("totalPages").asInt()).isEqualTo(1)
        assertThat(capped.path("hasNext").asBoolean()).isFalse()
        assertThat(names(capped)).doesNotContain("other-only")

        val exactCap = page(http.get("/ddays?size=100", user.access))
        assertThat(exactCap.path("size").asInt()).isEqualTo(100)
        assertThat(names(exactCap)).hasSize(25)

        val walked = mutableListOf<String>()
        for (index in 0..2) {
            val body = page(http.get("/ddays?page=$index&size=10", user.access))
            walked += names(body)
        }
        assertThat(walked).containsExactlyElementsOf((0..24).map { "item-%02d".format(it) })
        assertThat(walked.distinct()).hasSize(25)

        val emptyUser = signIn()
        val empty = page(http.get("/ddays?page=1", emptyUser.access))
        assertThat(names(empty)).isEmpty()
        assertThat(empty.path("page").asInt()).isEqualTo(1)
        assertThat(empty.path("size").asInt()).isEqualTo(20)
        assertThat(empty.path("totalElements").asInt()).isEqualTo(0)
        assertThat(empty.path("totalPages").asInt()).isEqualTo(0)
        assertThat(empty.path("hasNext").asBoolean()).isFalse()
    }

    @Test
    fun `visibility filters SQL and decrypted name ordering before counting and paging`() {
        val owner = signIn()
        val other = signIn()
        val datesAndNames =
            listOf(
                "2027-01-01" to "alpha",
                "2027-01-02" to "charlie",
                "2027-01-03" to "bravo",
                "2027-01-04" to "delta",
            )
        for ((index, entry) in datesAndNames.withIndex()) {
            val (date, name) = entry
            val result = http.post("/ddays", """{"name":"$name","date":"$date"}""", owner.access)
            assertThat(result.status).isEqualTo(201)
            if (index % 2 == 0) {
                val id = mapper.readTree(result.body).path("id").asString()
                assertThat(http.patch("/ddays/$id/hide", token = owner.access).status).isEqualTo(204)
            }
        }
        assertThat(http.post("/ddays", """{"name":"foreign","date":"2027-01-01"}""", other.access).status).isEqualTo(201)

        for ((filter, expected) in listOf(
            "visible" to listOf("charlie", "delta"),
            "hidden" to listOf("alpha", "bravo"),
            "all" to listOf("alpha", "charlie", "bravo", "delta"),
        )) {
            for (sort in listOf("date", "name")) {
                val sorted = if (sort == "name") expected.sorted() else expected
                sorted.forEachIndexed { index, name ->
                    val body = page(http.get("/ddays?visibility=$filter&sort=$sort,asc&size=1&page=$index", owner.access))
                    assertThat(names(body)).containsExactly(name)
                    assertThat(body.path("totalElements").asInt()).isEqualTo(expected.size)
                    assertThat(body.path("totalPages").asInt()).isEqualTo(expected.size)
                    assertThat(body.path("hasNext").asBoolean()).isEqualTo(index < sorted.lastIndex)
                    assertThat(
                        body
                            .path("content")
                            .get(0)
                            .path("hidden")
                            .asBoolean(),
                    ).isEqualTo(name == "alpha" || name == "bravo")
                }
            }
        }
        assertThat(names(page(http.get("/ddays", owner.access)))).containsExactly("charlie", "delta")
        val calendar = mapper.readTree(http.get("/schedules?year=2027&month=1", owner.access).body).path("ddays")
        assertThat((0 until calendar.size()).map { calendar.get(it).path("name").asString() }).containsExactly("charlie", "delta")
        for (value in listOf("unknown", "")) {
            val invalid = http.get("/ddays?visibility=$value", owner.access)
            assertThat(invalid.status).isEqualTo(400)
            assertThat(mapper.readTree(invalid.body).path("code").asString()).isEqualTo("INVALID_DDAY_VISIBILITY")
        }
    }

    @Test
    fun `sorts by each allowed field and direction and keeps an id tiebreaker`() {
        val user = signIn()
        insert(user.id, uuid(1), "zeta", "2026-01-01", 1_000, 3_000)
        insert(user.id, uuid(2), "alpha", "2026-01-01", 2_000, 1_000)
        insert(user.id, uuid(3), "mid", "2026-03-01", 1_500, 2_000)

        assertThat(names(page(http.get("/ddays", user.access)))).containsExactly("zeta", "alpha", "mid")
        assertThat(names(page(http.get("/ddays?sort=date,asc", user.access)))).containsExactly("zeta", "alpha", "mid")
        assertThat(names(page(http.get("/ddays?sort=date", user.access)))).containsExactly("zeta", "alpha", "mid")
        assertThat(names(page(http.get("/ddays?sort=date,desc", user.access)))).containsExactly("mid", "zeta", "alpha")
        assertThat(names(page(http.get("/ddays?sort=name,asc", user.access)))).containsExactly("alpha", "mid", "zeta")
        assertThat(names(page(http.get("/ddays?sort=name", user.access)))).containsExactly("alpha", "mid", "zeta")
        assertThat(names(page(http.get("/ddays?sort=name,DESC", user.access)))).containsExactly("zeta", "mid", "alpha")
        assertThat(names(page(http.get("/ddays?sort=createdAt,asc", user.access))))
            .containsExactly("zeta", "mid", "alpha")
        assertThat(names(page(http.get("/ddays?sort=createdAt,desc", user.access))))
            .containsExactly("alpha", "mid", "zeta")
        assertThat(names(page(http.get("/ddays?sort=updatedAt,asc", user.access))))
            .containsExactly("alpha", "mid", "zeta")
        assertThat(names(page(http.get("/ddays?sort=updatedAt,desc", user.access))))
            .containsExactly("zeta", "mid", "alpha")
        assertThat(names(page(http.get("/ddays?sort=date,asc&sort=name,desc", user.access))))
            .containsExactly("zeta", "alpha", "mid")
        assertThat(names(page(http.get("/ddays?sort=name,asc&sort=createdAt,desc", user.access))))
            .containsExactly("alpha", "mid", "zeta")

        val page0 = page(http.get("/ddays?page=0&size=2&sort=date,desc", user.access))
        val page1 = page(http.get("/ddays?page=1&size=2&sort=date,desc", user.access))
        assertThat(names(page0)).containsExactly("mid", "zeta")
        assertThat(names(page1)).containsExactly("alpha")
        assertThat(page0.path("hasNext").asBoolean()).isTrue()
        assertThat(page1.path("hasNext").asBoolean()).isFalse()
        assertThat(page0.path("totalElements").asInt()).isEqualTo(3)

        val item = page0.path("content").get(1)
        assertThat(item.path("name").asString()).isEqualTo("zeta")
        assertThat(item.path("date").asString()).isEqualTo("2026-01-01")
        assertThat(item.path("id").asString()).isEqualTo(uuid(1).toString())
        assertThat(item.has("createdAt")).isTrue()
        assertThat(item.has("updatedAt")).isTrue()
        assertThat(item.has("userId")).isFalse()
    }

    @Test
    fun `rejects invalid sort size and page without changing stored rows`() {
        val user = signIn()
        insert(user.id, uuid(1), "keep", "2026-05-05", 10, 10)

        assertError(http.get("/ddays?sort=userId,asc", user.access), "sort field is not allowed")
        assertError(http.get("/ddays?sort=id,asc", user.access), "sort field is not allowed")
        assertError(http.get("/ddays?sort=target_date,asc", user.access), "sort field is not allowed")
        assertError(http.get("/ddays?sort=Date,asc", user.access), "sort field is not allowed")
        assertError(http.get("/ddays?sort=created_at,desc", user.access), "sort field is not allowed")
        assertError(http.get("/ddays?sort=date,sideways", user.access), "sort direction is invalid")
        assertError(http.get("/ddays?sort=date,asc,extra", user.access), "sort is invalid")
        assertError(http.get("/ddays?sort=", user.access), "sort is invalid")
        assertError(http.get("/ddays?sort=name,asc&sort=name,desc", user.access), "sort field name is duplicated")
        assertError(
            http.get("/ddays?sort=name;delete from dday,asc", user.access),
            "sort field is not allowed",
        )
        val privateMarker = "private-canary-9383"
        assertError(http.get("/ddays?sort=$privateMarker,asc", user.access), "sort field is not allowed")
        assertError(http.get("/ddays?sort=date,$privateMarker", user.access), "sort direction is invalid")
        assertError(http.get("/ddays?page=-1", user.access), "page must be zero or greater")
        assertError(http.get("/ddays?page=-1&size=10&sort=date,asc", user.access), "page must be zero or greater")
        assertError(http.get("/ddays?size=0", user.access), "size must be at least 1")
        assertError(http.get("/ddays?size=-5", user.access), "size must be at least 1")
        assertError(http.get("/ddays?page=nope", user.access), "page is invalid")
        assertError(http.get("/ddays?page=1.5", user.access), "page is invalid")
        assertError(http.get("/ddays?size=nope", user.access), "size is invalid")
        assertError(http.get("/ddays?size=20.0", user.access), "size is invalid")
        assertError(http.get("/ddays?page=2147483648", user.access), "page is invalid")
        assertError(http.get("/ddays?size=100000000000", user.access), "size is invalid")

        assertThat(countDdays()).isEqualTo(1)
        assertThat(names(page(http.get("/ddays", user.access)))).containsExactly("keep")
    }

    @Test
    fun `pages stay inside the callers rows`() {
        val owner = signIn()
        val other = signIn()
        insert(owner.id, uuid(1), "owner-late", "2026-12-01", 30, 30)
        insert(owner.id, uuid(2), "owner-early", "2026-01-01", 10, 10)
        insert(other.id, uuid(3), "other-mid", "2026-06-01", 20, 20)
        insert(other.id, uuid(4), "other-early", "2026-02-01", 15, 15)

        val ownerPage = page(http.get("/ddays?page=0&size=10&sort=date,asc", owner.access))
        assertThat(names(ownerPage)).containsExactly("owner-early", "owner-late")
        assertThat(ownerPage.path("totalElements").asInt()).isEqualTo(2)
        assertThat(ownerPage.path("totalPages").asInt()).isEqualTo(1)
        assertThat(ownerPage.path("hasNext").asBoolean()).isFalse()

        val otherFirst = page(http.get("/ddays?page=0&size=1&sort=name,desc", other.access))
        val otherSecond = page(http.get("/ddays?page=1&size=1&sort=name,desc", other.access))
        assertThat(names(otherFirst)).containsExactly("other-mid")
        assertThat(names(otherSecond)).containsExactly("other-early")
        assertThat(otherFirst.path("totalElements").asInt()).isEqualTo(2)
        assertThat(otherFirst.path("hasNext").asBoolean()).isTrue()
        assertThat(otherSecond.path("hasNext").asBoolean()).isFalse()
        assertThat(names(otherFirst) + names(otherSecond)).doesNotContain("owner-early", "owner-late")

        val ownerByName = names(page(http.get("/ddays?sort=name,asc&size=100", owner.access)))
        assertThat(ownerByName).containsExactly("owner-early", "owner-late")
    }

    private fun page(result: HttpResult): JsonNode {
        assertThat(result.status).isEqualTo(200)
        return mapper.readTree(result.body)
    }

    private fun names(body: JsonNode): List<String> {
        val content = body.path("content")
        return (0 until content.size()).map { index -> content.get(index).path("name").asString() }
    }

    private fun assertError(
        result: HttpResult,
        message: String,
    ) {
        assertThat(result.status).isEqualTo(400)
        assertThat(mapper.readTree(result.body).path("error").asString()).isEqualTo(message)
    }

    private fun insert(
        userId: UUID,
        id: UUID,
        name: String,
        date: String,
        createdAt: Long,
        updatedAt: Long,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO dday (id, user_id, name, target_date, created_at, updated_at)
                VALUES (:id, :userId, :name, :targetDate, :createdAt, :updatedAt)
                """.trimIndent(),
            ).param("id", id)
            .param("userId", userId)
            .param("name", name)
            .param("targetDate", LocalDate.parse(date))
            .param("createdAt", Instant.ofEpochMilli(createdAt).atOffset(ZoneOffset.UTC))
            .param("updatedAt", Instant.ofEpochMilli(updatedAt).atOffset(ZoneOffset.UTC))
            .update()
    }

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

    private fun countDdays(): Long = jdbc.sql("SELECT COUNT(*) FROM dday").query(Long::class.java).single()

    private fun uuid(n: Int): UUID = UUID.fromString("00000000-0000-0000-0000-%012d".format(n))

    private data class Session(
        val access: String,
        val id: UUID,
    )
}
