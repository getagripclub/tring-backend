package club.getagrip.dday.dday

import club.getagrip.dday.auth.AuthHttp
import club.getagrip.dday.auth.HttpResult
import club.getagrip.dday.auth.oauthLoginJson
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import tools.jackson.databind.json.JsonMapper
import java.util.UUID

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DdayTagEndpointTest {
    @field:LocalServerPort
    var port: Int = 0

    private val http: AuthHttp by lazy { AuthHttp(port) }
    private val mapper = JsonMapper.builder().build()

    @Test
    fun `manages tags with stable ids and counts only tagged results`() {
        val owner = signIn()
        assertThat(http.get("/dday-tags").status).isEqualTo(401)
        val tag = id(http.post("/dday-tags", """{"name":"  여행  "}""", owner), 201)
        assertThat(http.post("/dday-tags", """{"name":"여행"}""", owner).status).isEqualTo(409)
        val added = id(createDday(owner, "A"), 201)
        createDday(owner, "B")
        val selection = """{"tagIds":["$tag","$tag"]}"""
        assertThat(http.put("/ddays/$added/tags", selection, owner).status).isEqualTo(200)

        val renamed = http.patch("/dday-tags/$tag", """{"name":"Trip"}""", owner)
        assertThat(id(renamed, 200)).isEqualTo(tag)
        assertThat(
            mapper
                .readTree(http.get("/ddays/$added/tags", owner).body)
                .get(0)
                .path("name")
                .asString(),
        ).isEqualTo("Trip")
        assertThat(
            mapper
                .readTree(http.get("/dday-tags", owner).body)
                .get(0)
                .path("id")
                .asString(),
        ).isEqualTo(tag)
        val page = mapper.readTree(http.get("/ddays?tagId=$tag&size=1", owner).body)
        assertThat(page.path("totalElements").asInt()).isEqualTo(1)
        assertThat(page.path("hasNext").asBoolean()).isFalse()
        assertThat(
            page
                .path("content")
                .get(0)
                .path("id")
                .asString(),
        ).isEqualTo(added)

        assertThat(http.delete("/dday-tags/$tag", owner).status).isEqualTo(204)
        assertThat(http.get("/ddays/$added", owner).status).isEqualTo(200)
        assertThat(mapper.readTree(http.get("/ddays/$added/tags", owner).body).size()).isZero()
        assertThat(mapper.readTree(http.get("/ddays?tagId=$tag", owner).body).path("totalElements").asInt()).isZero()
    }

    @Test
    fun `filters ignores foreign tags and rejects cross account tag mutation or assignment`() {
        val owner = signIn()
        val other = signIn()
        val tag = id(http.post("/dday-tags", """{"name":"Travel"}""", owner), 201)
        id(http.post("/dday-tags", """{"name":"Travel"}""", other), 201)
        val ownDday = id(createDday(owner, "A"), 201)
        val otherDday = id(createDday(other, "B"), 201)
        val selection = """{"tagIds":["$tag"]}"""
        assertThat(http.put("/ddays/$ownDday/tags", selection, owner).status).isEqualTo(200)
        assertThat(http.patch("/dday-tags/$tag", """{"name":"Foreign"}""", other).status).isEqualTo(404)
        assertThat(http.delete("/dday-tags/$tag", other).status).isEqualTo(404)
        assertThat(http.put("/ddays/$otherDday/tags", selection, other).status).isEqualTo(404)
        assertThat(http.get("/ddays/$ownDday/tags", other).status).isEqualTo(404)
        assertThat(http.put("/ddays/$ownDday/tags", selection, other).status).isEqualTo(404)
        assertThat(mapper.readTree(http.get("/ddays?tagId=$tag", other).body).path("totalElements").asInt()).isZero()
        assertThat(http.put("/ddays/$ownDday/tags", """{"tagIds":[null]}""", owner).status).isEqualTo(400)
        assertThat(http.put("/ddays/$ownDday/tags", """{"tagIds":[]}""", owner).status).isEqualTo(200)
        assertThat(mapper.readTree(http.get("/ddays/$ownDday/tags", owner).body).size()).isZero()
    }

    @Test
    fun `combines tag and visibility before paging and hides repeated calendar entries`() {
        val owner = signIn()
        val tag = id(http.post("/dday-tags", """{"name":"Travel"}""", owner), 201)
        val untagged =
            id(http.post("/ddays", """{"name":"Other","date":"2026-12-01","hidden":true}""", owner), 201)
        val visible = id(createDday(owner, "Visible"), 201)
        val hidden =
            id(
                http.post(
                    "/ddays",
                    """{"name":"Recurring private","date":"2026-12-25","repeat":"WEEKLY","hidden":true}""",
                    owner,
                ),
                201,
            )
        for (dday in listOf(visible, hidden)) {
            assertThat(http.put("/ddays/$dday/tags", """{"tagIds":["$tag"]}""", owner).status).isEqualTo(200)
        }

        val ownedHidden = http.get("/ddays?visibility=hidden&tagId=$tag&size=1", owner)
        assertThat(ownedHidden.status).isEqualTo(200)
        val page = mapper.readTree(ownedHidden.body)
        assertThat(page.path("totalElements").asInt()).isEqualTo(1)
        assertThat(
            page
                .path("content")
                .get(0)
                .path("id")
                .asString(),
        ).isEqualTo(hidden)
        assertThat(page.path("hasNext").asBoolean()).isFalse()
        val defaultPage = mapper.readTree(http.get("/ddays?tagId=$tag", owner).body)
        assertThat(
            defaultPage
                .path("content")
                .get(0)
                .path("id")
                .asString(),
        ).isEqualTo(visible)
        assertThat(defaultPage.path("totalElements").asInt()).isEqualTo(1)
        val all = mapper.readTree(http.get("/ddays?visibility=all&tagId=$tag", owner).body)
        assertThat(all.path("totalElements").asInt()).isEqualTo(2)
        assertThat(all.path("content").map { it.path("id").asString() }).doesNotContain(untagged)
        assertThat(mapper.readTree(http.get("/schedules?year=2027&month=1", owner).body).path("ddays")).isEmpty()
    }

    private fun signIn(): String {
        val subject = UUID.randomUUID().toString()
        val response = http.post("/auth/oauth/google", oauthLoginJson(subject, "$subject@example.com"))
        assertThat(response.status).isEqualTo(200)
        return mapper.readTree(response.body).path("accessToken").asString()
    }

    private fun createDday(
        owner: String,
        name: String,
    ): HttpResult = http.post("/ddays", """{"name":"$name","date":"2026-12-25"}""", owner)

    private fun id(
        response: HttpResult,
        status: Int,
    ): String {
        assertThat(response.status).isEqualTo(status)
        return mapper.readTree(response.body).path("id").asString()
    }
}
