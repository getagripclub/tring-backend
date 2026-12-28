package club.getagrip.tring.crypto

import club.getagrip.tring.auth.AuthHttp
import club.getagrip.tring.auth.oauthLoginJson
import club.getagrip.tring.dday.DdayNameBackfillService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.jdbc.core.simple.JdbcClient
import tools.jackson.databind.json.JsonMapper
import java.util.UUID

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DdayEncryptionEndpointTest {
    @field:LocalServerPort
    var port: Int = 0

    @Autowired
    lateinit var jdbc: JdbcClient

    @Autowired
    lateinit var backfill: DdayNameBackfillService

    private val http by lazy { AuthHttp(port) }
    private val mapper = JsonMapper.builder().build()

    @Test
    fun `plaintext API round trip stores randomized ciphertext and reads through month and list`() {
        val login = signIn()
        val name = "비공개-병원 예약 🌱"
        val created = create(login, name)
        val another = create(login, name)
        assertThat(stored(created).first).doesNotContain(name).isNotEqualTo(stored(another).first)
        assertThat(stored(created).second).isEqualTo(1)
        assertThat(http.get("/ddays/$created", login.access).body).contains(name)
        assertThat(http.get("/schedules?year=2028&month=2", login.access).body).contains(name)
        val updated = "수정한 일정"
        val result = http.put("/ddays/$created", body(updated), login.access)
        assertThat(result.status).isEqualTo(200)
        assertThat(result.body).contains(updated)
        assertThat(stored(created).first).doesNotContain(updated, name)
        assertThat(http.get("/ddays/$created", signIn().access).status).isEqualTo(404)
        assertThat(http.delete("/ddays/$created", login.access).status).isEqualTo(204)
    }

    @Test
    fun `legacy and encrypted titles sort together before slicing and backfill preserves timestamps`() {
        val login = signIn()
        val legacy = UUID.randomUUID()
        jdbc
            .sql(
                """
                INSERT INTO dday (id,user_id,name,target_date,created_at,updated_at)
                VALUES (:id,:user,'가나다','2028-02-29',TIMESTAMPTZ '2026-01-01 00:00:00+00',TIMESTAMPTZ '2026-01-01 00:00:00+00')
                """.trimIndent(),
            ).param("id", legacy)
            .param("user", login.id)
            .update()
        val before = mapper.readTree(http.get("/ddays/$legacy", login.access).body)
        create(login, "zeta")
        create(login, "alpha")
        create(login, "가나다")
        val names =
            (0..1).flatMap { index ->
                val response = http.get("/ddays?sort=name,asc&page=$index&size=2", login.access)
                assertThat(response.status).isEqualTo(200)
                val content = mapper.readTree(response.body).path("content")
                (0 until content.size()).map { content.get(it).path("name").asString() }
            }
        assertThat(names).containsExactly("alpha", "zeta", "가나다", "가나다")
        assertThat(stored(legacy).second).isZero()
        assertThat(backfill.migrateBatch()).isGreaterThanOrEqualTo(1)
        assertThat(stored(legacy).first).doesNotContain("가나다")
        assertThat(stored(legacy).second).isEqualTo(1)
        assertThat(backfill.migrateBatch()).isZero()
        assertThat(mapper.readTree(http.get("/ddays/$legacy", login.access).body)).isEqualTo(before)
    }

    @Test
    fun `ciphertext copied between records fails closed rather than being returned as plaintext`() {
        val login = signIn()
        val first = create(login, "secret-one")
        val second = create(login, "secret-two")
        val ciphertext = stored(first).first
        jdbc
            .sql("UPDATE dday SET name=:ciphertext WHERE id=:id")
            .param("ciphertext", ciphertext)
            .param("id", second)
            .update()
        val response = http.get("/ddays/$second", login.access)
        assertThat(response.status).isEqualTo(500)
        assertThat(response.body).doesNotContain(ciphertext, "secret-one", "secret-two")
    }

    @Test
    fun `database constraint errors omit rejected row details from exceptions`() {
        val marker = "synthetic-private-data"
        jdbc.sql("CREATE TABLE fixture_private_error (value TEXT CHECK (length(value) = 0))").update()
        try {
            val failure =
                runCatching {
                    jdbc.sql("INSERT INTO fixture_private_error (value) VALUES (:value)").param("value", marker).update()
                }.exceptionOrNull()
            assertThat(failure).isInstanceOf(org.springframework.dao.DataIntegrityViolationException::class.java)
            val messages = generateSequence(failure) { it.cause }.map { it.message.orEmpty() }.toList()
            assertThat(messages).allSatisfy { assertThat(it).doesNotContain(marker, "Failing row contains") }
        } finally {
            jdbc.sql("DROP TABLE fixture_private_error").update()
        }
    }

    @Test
    fun `name sorting stays bounded while date pagination remains available`() {
        val login = signIn()
        jdbc
            .sql(
                """
                INSERT INTO dday (id,user_id,name,target_date,created_at,updated_at)
                SELECT gen_random_uuid(), :user, 'fixture-' || n, DATE '2028-02-29', NOW(), NOW()
                FROM generate_series(1,10001) AS n
                """.trimIndent(),
            ).param("user", login.id)
            .update()
        try {
            assertThat(http.get("/ddays?sort=name,asc&size=1", login.access).status).isEqualTo(422)
            val page = http.get("/ddays?sort=date,asc&size=1", login.access)
            assertThat(page.status).isEqualTo(200)
            assertThat(mapper.readTree(page.body).path("totalElements").asInt()).isEqualTo(10001)
        } finally {
            jdbc.sql("DELETE FROM dday WHERE user_id=:user").param("user", login.id).update()
        }
    }

    @Test
    fun `a failing backfill rolls back every row in the transaction`() {
        val login = signIn()
        val first = UUID.fromString("00000000-0000-0000-0000-000000000001")
        val second = UUID.fromString("00000000-0000-0000-0000-000000000002")
        for (id in listOf(first, second)) {
            jdbc
                .sql(
                    """
                    INSERT INTO dday (id,user_id,name,target_date,created_at,updated_at)
                    VALUES (:id,:user,'legacy-fixture',DATE '2028-02-29',NOW(),NOW())
                    """.trimIndent(),
                ).param("id", id)
                .param("user", login.id)
                .update()
        }
        jdbc.sql("ALTER TABLE dday ADD CONSTRAINT fixture_backfill_reject CHECK (id <> '$second' OR name_format=0)").update()
        try {
            org.assertj.core.api.Assertions
                .assertThatThrownBy { backfill.migrateBatch() }
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException::class.java)
            assertThat(stored(first)).isEqualTo("legacy-fixture" to 0)
            assertThat(stored(second)).isEqualTo("legacy-fixture" to 0)
        } finally {
            jdbc.sql("ALTER TABLE dday DROP CONSTRAINT fixture_backfill_reject").update()
            jdbc.sql("DELETE FROM dday WHERE user_id=:user").param("user", login.id).update()
        }
    }

    private fun stored(id: UUID): Pair<String, Int> =
        jdbc
            .sql("SELECT name, name_format FROM dday WHERE id = :id")
            .param("id", id)
            .query { rs, _ -> rs.getString(1) to rs.getInt(2) }
            .single()

    private fun body(name: String) = """{"name":"$name","date":"2028-02-29"}"""

    private fun create(
        login: Login,
        name: String,
    ): UUID {
        val result = http.post("/ddays", body(name), login.access)
        assertThat(result.status).isEqualTo(201)
        assertThat(result.body).contains(name)
        return UUID.fromString(mapper.readTree(result.body).path("id").asString())
    }

    private fun signIn(): Login {
        val result = http.post("/auth/oauth/google", oauthLoginJson(UUID.randomUUID().toString()))
        assertThat(result.status).isEqualTo(200)
        val json = mapper.readTree(result.body)
        return Login(UUID.fromString(json.path("user").path("id").asString()), json.path("accessToken").asString())
    }

    private data class Login(
        val id: UUID,
        val access: String,
    )
}
