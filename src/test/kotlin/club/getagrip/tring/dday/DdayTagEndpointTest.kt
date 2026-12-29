package club.getagrip.tring.dday

import club.getagrip.tring.auth.AuthHttp
import club.getagrip.tring.auth.HttpResult
import club.getagrip.tring.auth.oauthLoginJson
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mockingDetails
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DdayTagEndpointTest(
    @Autowired private val jdbc: JdbcClient,
) {
    @MockitoSpyBean
    lateinit var tagRepository: DdayTagRepository

    @field:LocalServerPort
    var port: Int = 0

    private val http by lazy { AuthHttp(port) }
    private val mapper = JsonMapper.builder().build()

    @BeforeEach
    fun clear() {
        jdbc.sql("DELETE FROM app_user").update()
    }

    @Test
    fun `creates encrypted tags with normalized color and patches only specified fields`() {
        val owner = login()
        val other = login()
        val first = createTag(owner, "  Z-private  ", "#aBc123")
        val second = createTag(owner, "A-private")
        val otherSame = createTag(other, "Z-private")
        val firstId = first.path("id").asString()
        val otherId = otherSame.path("id").asString()
        assertThat(first.path("name").asString()).isEqualTo("Z-private")
        assertThat(first.path("color").asString()).isEqualTo("#ABC123")
        assertThat(first.has("userId")).isFalse()
        assertThat(first.has("nameCiphertext")).isFalse()
        assertThat(first.has("nameHash")).isFalse()
        assertThat(ciphertext(firstId)).doesNotContain("Z-private").isNotEqualTo(ciphertext(otherId))
        assertThat(nameHash(firstId)).hasSize(32).isNotEqualTo(nameHash(otherId))
        assertThat(http.post("/dday-tags", """{"name":"Z-private","color":"#000000"}""", owner.access).status).isEqualTo(409)
        assertThat(names(json(http.get("/dday-tags", owner.access), 200))).containsExactly("A-private", "Z-private")
        val originalCiphertext = ciphertext(firstId)
        val originalHash = nameHash(firstId)
        val changedColor = json(http.patch("/dday-tags/$firstId", """{"color":"#ff00ff"}""", owner.access), 200)
        assertThat(changedColor.path("name").asString()).isEqualTo("Z-private")
        assertThat(changedColor.path("color").asString()).isEqualTo("#FF00FF")
        assertThat(ciphertext(firstId)).isEqualTo(originalCiphertext)
        assertThat(nameHash(firstId)).isEqualTo(originalHash)
        val renamed = json(http.patch("/dday-tags/$firstId", """{"name":"New-private"}""", owner.access), 200)
        assertThat(renamed.path("name").asString()).isEqualTo("New-private")
        assertThat(renamed.path("color").asString()).isEqualTo("#FF00FF")
        assertThat(ciphertext(firstId)).doesNotContain("New-private").isNotEqualTo(originalCiphertext)
        assertThat(nameHash(firstId)).isNotEqualTo(originalHash)
        assertThat(http.patch("/dday-tags/$firstId", """{"name":"A-private"}""", owner.access).status).isEqualTo(409)
        assertThat(http.patch("/dday-tags/$firstId", """{"name":"Both","color":"#000000"}""", owner.access).status).isEqualTo(200)
        assertThat(names(json(http.get("/dday-tags", owner.access), 200))).containsExactly("A-private", "Both")
        assertThat(http.delete("/dday-tags/${second.path("id").asString()}", owner.access).status).isEqualTo(204)
        assertThat(names(json(http.get("/dday-tags", other.access), 200))).containsExactly("Z-private")
    }

    @Test
    fun `blind index remains stable on exact normalized name and writes need not scan other tags`() {
        val owner = login()
        val first = createTag(owner, "same").path("id").asString()
        val firstHash = nameHash(first)
        val firstCipher = ciphertext(first)
        assertThat(http.delete("/dday-tags/$first", owner.access).status).isEqualTo(204)
        val replacement = createTag(owner, "  same  ").path("id").asString()
        assertThat(nameHash(replacement)).isEqualTo(firstHash)
        assertThat(ciphertext(replacement)).isNotEqualTo(firstCipher)
        val caseVariant = createTag(owner, "Same").path("id").asString()
        assertThat(nameHash(caseVariant)).isNotEqualTo(firstHash)
        // A corrupt unrelated record is not touched by create or rename, unlike a full
        // decrypted scan. Reads fail closed if the stored equality index is tampered.
        jdbc
            .sql("UPDATE dday_tag SET name_hash=decode(repeat('22',32),'hex') WHERE id=:id")
            .param("id", UUID.fromString(caseVariant))
            .update()
        val fresh = createTag(owner, "fresh").path("id").asString()
        assertThat(http.patch("/dday-tags/$fresh", """{"name":"renamed"}""", owner.access).status).isEqualTo(200)
        assertThat(http.post("/dday-tags", """{"name":"same","color":"#000000"}""", owner.access).status).isEqualTo(409)
        val corrupt = http.get("/dday-tags", owner.access)
        assertThat(corrupt.status).isEqualTo(500)
        assertThat(corrupt.body).doesNotContain("Same").doesNotContain("2222222222222222")
    }

    @Test
    fun `name color and assignment requests reject invalid values without changing prior state`() {
        val owner = login()
        val tag = createTag(owner, "tag")
        val id = tag.path("id").asString()
        val dday = createDday(owner, "event", "2027-01-01")
        for (body in listOf(
            """{}""",
            """{"name":null,"color":"#ABCDEF"}""",
            """{"name":" ","color":"#ABCDEF"}""",
            """{"name":"${"a".repeat(41)}","color":"#ABCDEF"}""",
            """{"name":"bad\u0000name","color":"#ABCDEF"}""",
            """{"name":"tag","color":null}""",
            """{"name":"tag","color":"#abc"}""",
            """{"name":"tag","color":"#AABBCCDD"}""",
            """{"name":"tag","color":"red"}""",
            """{"name":"tag","color":"#GG0000"}""",
        )) {
            assertThat(http.post("/dday-tags", body, owner.access).status).isEqualTo(400)
        }
        for (body in listOf("""{}""", """{"name":null}""", """{"color":null}""", """{"name":" "}""", """{"color":"#12AB"}""")) {
            assertThat(http.patch("/dday-tags/$id", body, owner.access).status).isEqualTo(400)
        }
        assign(owner, dday, id)
        for (body in listOf(
            """{}""",
            """{"tagIds":null}""",
            """{"tagIds":[null]}""",
            """{"tagIds":[${List(11) { "\"$id\"" }.joinToString(",")}]}""",
        )) {
            assertThat(http.put("/ddays/$dday/tags", body, owner.access).status).isEqualTo(400)
        }
        assertThat(ids(json(http.get("/ddays/$dday/tags", owner.access), 200))).containsExactly(id)
        assertThat(json(http.get("/dday-tags", owner.access), 200).get(0)).isEqualTo(tag)
    }

    @Test
    fun `tag filtering combines visibility and recurrence before both pagination and decrypted name sort`() {
        val owner = login()
        val other = login()
        val tag = createTag(owner, "filter").path("id").asString()
        val extra = createTag(owner, "extra").path("id").asString()
        val foreign = createTag(other, "filter").path("id").asString()
        val first = createDday(owner, "Zulu", "2027-01-01")
        val second = createDday(owner, "Alpha", "2027-01-02", recurring = true)
        val hidden = createDday(owner, "Hidden", "2027-01-03")
        createDday(owner, "Unrelated", "2027-01-04")
        assign(owner, first, tag, extra)
        assign(owner, second, tag)
        assign(owner, hidden, tag)
        assertThat(http.patch("/ddays/$hidden/hide", token = owner.access).status).isEqualTo(204)
        val page = json(http.get("/ddays?tagId=$tag&size=1&sort=name,asc", owner.access), 200)
        assertThat(names(page.path("content"))).containsExactly("Alpha")
        assertThat(page.path("totalElements").asInt()).isEqualTo(2)
        assertThat(page.path("totalPages").asInt()).isEqualTo(2)
        assertThat(page.path("hasNext").asBoolean()).isTrue()
        val next = json(http.get("/ddays?tagId=$tag&size=1&page=1&sort=name,asc", owner.access), 200)
        assertThat(names(next.path("content"))).containsExactly("Zulu")
        assertThat(next.path("hasNext").asBoolean()).isFalse()
        val date = json(http.get("/ddays?tagId=$tag&size=1", owner.access), 200)
        assertThat(names(date.path("content"))).containsExactly("Zulu")
        assertThat(date.path("totalElements").asInt()).isEqualTo(2)
        assertThat(
            names(json(http.get("/ddays?tagId=$tag&visibility=hidden", owner.access), 200).path("content")),
        ).containsExactly("Hidden")
        assertThat(json(http.get("/ddays?tagId=$tag&visibility=all", owner.access), 200).path("totalElements").asInt()).isEqualTo(3)
        assertThat(json(http.get("/ddays?tagId=$foreign&visibility=all", owner.access), 200).path("totalElements").asInt()).isZero()
        assertThat(json(http.get("/ddays?tagId=${UUID.randomUUID()}", owner.access), 200).path("totalElements").asInt()).isZero()
        assertThat(json(http.get("/ddays/$second", owner.access), 200).path("recurrence").path("frequency").asString()).isEqualTo("MONTHLY")
        assertThat(json(http.get("/schedules?year=2027&month=1", owner.access), 200).path("ddays").size()).isEqualTo(3)
        assertThat(http.delete("/dday-tags/$tag", owner.access).status).isEqualTo(204)
        assertThat(http.get("/ddays/$second", owner.access).status).isEqualTo(200)
        assertThat(ids(json(http.get("/ddays/$first/tags", owner.access), 200))).containsExactly(extra)
        assign(owner, first)
        assertThat(ids(json(http.get("/ddays/$first/tags", owner.access), 200))).isEmpty()
    }

    @Test
    fun `ciphertext moved to another tag fails closed and deleting a D-Day leaves its tag intact`() {
        val owner = login()
        val a = createTag(owner, "private-A").path("id").asString()
        val b = createTag(owner, "private-B").path("id").asString()
        val dday = createDday(owner, "event", "2027-01-01")
        assign(owner, dday, a, a)
        assertThat(ids(json(http.get("/ddays/$dday/tags", owner.access), 200))).containsExactly(a)
        assertThat(http.delete("/ddays/$dday", owner.access).status).isEqualTo(204)
        assertThat(ids(json(http.get("/dday-tags", owner.access), 200))).containsExactly(a, b)
        assertThat(jdbc.sql("SELECT COUNT(*) FROM dday_tag_assignment").query(Long::class.java).single()).isZero()
        jdbc
            .sql("UPDATE dday_tag SET name_ciphertext=:cipher WHERE id=:id")
            .param("cipher", ciphertext(a))
            .param("id", UUID.fromString(b))
            .update()
        val failure = http.get("/dday-tags", owner.access)
        assertThat(failure.status).isEqualTo(500)
        assertThat(failure.body).doesNotContain("private-A").doesNotContain("private-B").doesNotContain(ciphertext(a))
    }

    @Test
    fun `concurrent create and rename cannot introduce duplicate decrypted names and independent edits are preserved`() {
        val owner = login()
        val create = { http.post("/dday-tags", """{"name":"duplicate","color":"#ABCDEF"}""", owner.access) }
        assertThat(race(create, create).map { it.status }).containsExactlyInAnyOrder(201, 409)
        val a = createTag(owner, "a").path("id").asString()
        val b = createTag(owner, "b").path("id").asString()
        assertThat(
            race(
                { http.patch("/dday-tags/$a", """{"name":"b"}""", owner.access) },
                { http.patch("/dday-tags/$b", """{"name":"a"}""", owner.access) },
            ).map { it.status },
        ).containsExactly(409, 409)
        assertThat(
            race(
                { http.patch("/dday-tags/$a", """{"name":"same"}""", owner.access) },
                { http.patch("/dday-tags/$b", """{"name":"same"}""", owner.access) },
            ).map { it.status },
        ).containsExactlyInAnyOrder(200, 409)
        assertThat(
            race(
                { http.patch("/dday-tags/$a", """{"name":"combined"}""", owner.access) },
                { http.patch("/dday-tags/$a", """{"color":"#010203"}""", owner.access) },
            ).map { it.status },
        ).containsExactly(200, 200)
        val result = json(http.get("/dday-tags", owner.access), 200).first { it.path("id").asString() == a }
        assertThat(result.path("name").asString()).isEqualTo("combined")
        assertThat(result.path("color").asString()).isEqualTo("#010203")
    }

    @Test
    fun `concurrent reciprocal renames reject both occupied names after locking separate rows`() {
        val owner = login()
        val a = createTag(owner, "a").path("id").asString()
        val b = createTag(owner, "b").path("id").asString()
        val ownerId =
            jdbc
                .sql("SELECT user_id FROM dday_tag WHERE id=:id")
                .param("id", UUID.fromString(a))
                .query(UUID::class.java)
                .single()
        // Both real SELECT FOR UPDATE calls must finish before either rename proceeds.
        // This forces the former unique-index lock cycle instead of relying on scheduling.
        val rowsLocked = CountDownLatch(2)
        for (id in listOf(a, b)) {
            doAnswer {
                val tag = it.callRealMethod()
                rowsLocked.countDown()
                check(rowsLocked.await(5, TimeUnit.SECONDS))
                tag
            }.`when`(tagRepository).findOwned(ownerId, UUID.fromString(id))
        }
        val responses =
            race(
                { http.patch("/dday-tags/$a", """{"name":"b"}""", owner.access) },
                { http.patch("/dday-tags/$b", """{"name":"a"}""", owner.access) },
            )
        assertThat(responses.map { it.status }).containsExactly(409, 409)
        // A 409 returned by PostgreSQL after a write is not sufficient: the occupied
        // target must be rejected before either unique-index UPDATE can be attempted.
        assertThat(mockingDetails(tagRepository).invocations.none { it.method.name.startsWith("update") }).isTrue()
        assertThat(names(json(http.get("/dday-tags", owner.access), 200))).containsExactly("a", "b")
    }

    @Test
    fun `concurrent creation and rename to the same unused name allow exactly one winner`() {
        val owner = login()
        val existing = createTag(owner, "original").path("id").asString()
        repeat(5) { attempt ->
            val name = "target-$attempt"
            val replies =
                race(
                    { http.post("/dday-tags", """{"name":"$name","color":"#ABCDEF"}""", owner.access) },
                    { http.patch("/dday-tags/$existing", """{"name":"$name"}""", owner.access) },
                )
            assertThat(replies.map { it.status }).isIn(listOf(201, 409), listOf(409, 200))
            assertThat(names(json(http.get("/dday-tags", owner.access), 200)).count { it == name }).isEqualTo(1)
        }
    }

    @Test
    fun `concurrent replacements and deletion of a selected tag leave no partial or dangling associations`() {
        val owner = login()
        val dday = createDday(owner, "event", "2027-01-01")
        val a = createTag(owner, "a").path("id").asString()
        val b = createTag(owner, "b").path("id").asString()
        val c = createTag(owner, "c").path("id").asString()
        val replies =
            race(
                { http.put("/ddays/$dday/tags", """{"tagIds":["$a","$b"]}""", owner.access) },
                { http.put("/ddays/$dday/tags", """{"tagIds":["$b","$c"]}""", owner.access) },
            )
        assertThat(replies.map { it.status }).containsExactly(200, 200)
        val final = ids(json(http.get("/ddays/$dday/tags", owner.access), 200)).toSet()
        assertThat(final).isIn(setOf(a, b), setOf(b, c))
        val deletionRace =
            race(
                { http.put("/ddays/$dday/tags", """{"tagIds":["$a","$c"]}""", owner.access) },
                { http.delete("/dday-tags/$a", owner.access) },
            )
        assertThat(deletionRace[0].status).isIn(200, 404)
        assertThat(deletionRace[1].status).isEqualTo(204)
        assertThat(ids(json(http.get("/ddays/$dday/tags", owner.access), 200))).doesNotContain(a)
        assertThat(http.get("/ddays/$dday", owner.access).status).isEqualTo(200)
        val withdrawalRace =
            race(
                { http.put("/ddays/$dday/tags", """{"tagIds":["$c"]}""", owner.access) },
                { http.deleteJson("/user", """{"provider":"google","token":"${owner.subject}"}""", owner.access) },
            )
        assertThat(withdrawalRace[0].status).isIn(200, 401, 404)
        assertThat(withdrawalRace[1].status).isEqualTo(204)
        assertThat(jdbc.sql("SELECT COUNT(*) FROM dday_tag").query(Long::class.java).single()).isZero()
        assertThat(jdbc.sql("SELECT COUNT(*) FROM dday_tag_assignment").query(Long::class.java).single()).isZero()
    }

    private fun login(): Session {
        val subject = UUID.randomUUID().toString()
        val result = json(http.post("/auth/oauth/google", oauthLoginJson(subject)), 200)
        return Session(subject, result.path("accessToken").asString())
    }

    private fun createTag(
        session: Session,
        name: String,
        color: String = "#ABCDEF",
    ): JsonNode = json(http.post("/dday-tags", """{"name":"$name","color":"$color"}""", session.access), 201)

    private fun createDday(
        session: Session,
        name: String,
        date: String,
        recurring: Boolean = false,
    ): String {
        val recurrence = if (recurring) ""","recurrence":{"frequency":"MONTHLY","dayOfMonth":2}""" else ""
        return json(http.post("/ddays", """{"name":"$name","date":"$date"$recurrence}""", session.access), 201)
            .path("id")
            .asString()
    }

    private fun assign(
        session: Session,
        dday: String,
        vararg ids: String,
    ) {
        json(http.put("/ddays/$dday/tags", """{"tagIds":[${ids.joinToString(",") { "\"$it\"" }}]}""", session.access), 200)
    }

    private fun nameHash(id: String): ByteArray =
        jdbc
            .sql("SELECT name_hash FROM dday_tag WHERE id=:id")
            .param("id", UUID.fromString(id))
            .query { rs, _ -> rs.getBytes(1) }
            .single()

    private fun ciphertext(id: String): String =
        jdbc
            .sql("SELECT name_ciphertext FROM dday_tag WHERE id=:id")
            .param("id", UUID.fromString(id))
            .query(String::class.java)
            .single()

    private fun race(
        first: () -> HttpResult,
        second: () -> HttpResult,
    ): List<HttpResult> {
        val gate = CountDownLatch(1)
        val futures =
            listOf(first, second).map { action ->
                CompletableFuture.supplyAsync {
                    check(gate.await(10, TimeUnit.SECONDS))
                    action()
                }
            }
        gate.countDown()
        return futures.map { it.get(15, TimeUnit.SECONDS) }
    }

    private fun json(
        result: HttpResult,
        status: Int,
    ): JsonNode {
        assertThat(result.status).isEqualTo(status)
        return mapper.readTree(result.body)
    }

    private fun names(node: JsonNode): List<String> = (0 until node.size()).map { node.get(it).path("name").asString() }

    private fun ids(node: JsonNode): List<String> = (0 until node.size()).map { node.get(it).path("id").asString() }

    private data class Session(
        val subject: String,
        val access: String,
    )
}
