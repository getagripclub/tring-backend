package club.getagrip.tring.contract

import club.getagrip.tring.auth.AuthHttp
import club.getagrip.tring.auth.HttpResult
import club.getagrip.tring.auth.oauthLoginJson
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.util.UUID

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["spring.application.name=tring-api-contract"],
)
class ApiContractTest {
    @field:LocalServerPort
    var port: Int = 0

    private val http by lazy { AuthHttp(port) }
    private val mapper = JsonMapper.builder().build()

    @Test
    fun `moving and deleting a D-Day updates both read APIs only for its owner`() {
        val owner = login().access
        val visitor = login().access
        val id = create(owner, "2028-02-29")
        val visitorId = create(visitor, "2028-02-29")
        assertThat(month(owner, 2)).containsExactly(id)
        assertThat(month(visitor, 2)).containsExactly(visitorId)

        json(http.put("/ddays/$id", event("2028-03-01"), owner), 200)
        assertThat(month(owner, 2)).isEmpty()
        assertThat(month(owner, 3)).containsExactly(id)
        assertThat(month(visitor, 2)).containsExactly(visitorId)
        assertThat(month(visitor, 3)).isEmpty()
        assertThat(
            snapshot(owner)
                .path("content")
                .first()
                .path("date")
                .asString(),
        ).isEqualTo("2028-03-01")

        assertThat(http.delete("/ddays/$id", owner).status).isEqualTo(204)
        assertThat(http.delete("/ddays/$id", owner).status).isEqualTo(404)
        assertThat(month(owner, 3)).isEmpty()
        assertThat(snapshot(owner).path("content")).isEmpty()
        assertThat(month(visitor, 2)).containsExactly(visitorId)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "{",
            "[]",
            """{"name":"Trip","date":null}""",
            """{"name":"Trip","date":"2027-02-29"}""",
            """{"name":"Trip","date":"2028-02-29T00:00:00+09:00"}""",
            """{"name":"Trip"}""",
        ],
    )
    fun `invalid input changes neither existing rows nor list totals`(body: String) {
        val owner = login().access
        val id = create(owner, "2028-02-29")
        val before = snapshot(owner)
        reject(http.post("/ddays", body, owner), 400)
        reject(http.patch("/ddays/$id", body, owner), 400)
        assertThat(snapshot(owner)).isEqualTo(before)
        assertThat(month(owner, 2)).containsExactly(id)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "/schedules?year=2028&month=-1",
            "/schedules?year=2028&month=NaN",
            "/schedules?year=2147483648&month=2",
            "/ddays?page=2147483648",
            "/ddays?size=1.5",
            "/ddays?sort=date,sideways",
        ],
    )
    fun `invalid queries report a client error without breaking the following read`(path: String) {
        val owner = login().access
        val id = create(owner, "2028-02-29")
        reject(http.get(path, owner), 400)
        assertThat(month(owner, 2)).containsExactly(id)
    }

    @Test
    fun `equal provider emails do not merge accounts or expose schedule data`() {
        val providerSubject = UUID.randomUUID().toString()
        val email = "$providerSubject@example.test"
        val google = login("google", providerSubject, email)
        val kakao = login("kakao", providerSubject, email)
        assertThat(kakao.userId).isNotEqualTo(google.userId)
        assertThat(login("GOOGLE", providerSubject, email.uppercase()).userId).isEqualTo(google.userId)
        val id = create(google.access, "2028-02-29")
        assertThat(month(kakao.access, 2)).isEmpty()
        val missing = http.get("/ddays/${UUID.randomUUID()}", kakao.access)
        assertThat(missing.status).isEqualTo(404)
        val forbidden = http.put("/ddays/$id", event("2028-03-01"), kakao.access)
        assertThat(forbidden.status).isEqualTo(missing.status)
        assertThat(mapper.readTree(forbidden.body)).isEqualTo(mapper.readTree(missing.body))
        assertThat(month(google.access, 2)).containsExactly(id)
        assertThat(month(google.access, 3)).isEmpty()
    }

    @Test
    fun `reusing a predecessor does not revoke the same users other device`() {
        val subject = UUID.randomUUID().toString()
        val first = login(subject = subject)
        val second = login(subject = subject)
        val id = create(first.access, "2028-02-29")
        val firstReplacement = json(refresh(first.refresh), 200).path("refreshToken").asString()
        reject(refresh(first.refresh), 401)
        reject(refresh(firstReplacement), 401)

        val secondReplacement = json(refresh(second.refresh), 200).path("accessToken").asString()
        val session = json(http.get("/users/me", secondReplacement), 200)
        assertThat(session.path("id").asString()).isEqualTo(first.userId)
        assertThat(month(secondReplacement, 2)).containsExactly(id)
    }

    private fun create(
        access: String,
        date: String,
    ): String = json(http.post("/ddays", event(date), access), 201).path("id").asString()

    private fun event(date: String): String = """{"name":"Trip","date":"$date"}"""

    private fun month(
        access: String,
        month: Int,
    ): List<String> =
        json(http.get("/schedules?year=2028&month=$month", access), 200)
            .path("ddays")
            .asSequence()
            .map {
                it.path("id").asString()
            }.toList()

    private fun snapshot(access: String): JsonNode = json(http.get("/ddays", access), 200)

    private fun refresh(token: String): HttpResult = http.post("/auth/refresh", """{"refreshToken":"$token"}""")

    private fun json(
        result: HttpResult,
        status: Int,
    ): JsonNode {
        assertThat(result.status).isEqualTo(status)
        return mapper.readTree(result.body)
    }

    private fun reject(
        result: HttpResult,
        status: Int,
    ) {
        assertThat(json(result, status).path("error").asString()).isNotBlank()
    }

    private fun login(
        provider: String = "google",
        subject: String = UUID.randomUUID().toString(),
        email: String? = null,
    ): Session {
        val result = json(http.post("/auth/oauth/$provider", oauthLoginJson(subject, email)), 200)
        return Session(
            access = result.path("accessToken").asString(),
            refresh = result.path("refreshToken").asString(),
            userId = result.path("user").path("id").asString(),
        )
    }

    private data class Session(
        val access: String,
        val refresh: String,
        val userId: String,
    )
}
