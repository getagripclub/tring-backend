package club.getagrip.tring.dday

import club.getagrip.dday.time.UtcTimestampMigration
import club.getagrip.tring.auth.AuthHttp
import club.getagrip.tring.auth.AuthenticationRequiredException
import club.getagrip.tring.auth.oauthLoginJson
import club.getagrip.tring.crypto.DdayTagNameIndex
import club.getagrip.tring.database.verifyTagNameIndexKey
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.clearInvocations
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.json.JsonMapper
import tring.testsupport.TestPostgres
import java.sql.DriverManager
import java.time.LocalDate
import java.util.UUID
import javax.sql.DataSource

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "spring.application.name=tring-dday-rls-test",
        "spring.datasource.hikari.maximum-pool-size=1",
        "spring.datasource.hikari.minimum-idle=1",
        "tring.admin.token=test-rls-admin",
    ],
)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class DdayRlsContextTest(
    @Autowired private val jdbc: JdbcClient,
    @Autowired private val ddays: DdayService,
    @Autowired private val pushDelivery: club.getagrip.tring.notification.PushDelivery,
    @Autowired private val backfill: DdayNameBackfillService,
    @Autowired private val dataSource: DataSource,
    @Autowired transactionManager: PlatformTransactionManager,
) {
    @MockitoSpyBean
    lateinit var scope: AuthenticatedDdayScope

    @field:LocalServerPort
    var port: Int = 0

    private val http by lazy { AuthHttp(port) }
    private val mapper = JsonMapper.builder().build()
    private val tx = TransactionTemplate(transactionManager)

    @BeforeEach
    fun clearSyntheticRows() {
        fixture.admin { it.executeUpdate("DELETE FROM $schema.app_user") }
        assertThat(jdbc.sql("SELECT current_user").query(String::class.java).single()).isEqualTo(role)
    }

    @AfterEach
    fun clearContext() {
        SecurityContextHolder.clearContext()
    }

    @Test
    fun `runtime role is restricted and unrelated endpoints never bind D-Day scope`() {
        assertThat(
            jdbc
                .sql(
                    """
                    SELECT NOT (rolsuper OR rolbypassrls OR rolcreatedb OR rolcreaterole OR rolreplication OR rolinherit)
                        AND NOT EXISTS (SELECT FROM pg_auth_members WHERE member = pg_roles.oid)
                        AND oid <> (SELECT relowner FROM pg_class WHERE oid='dday'::regclass)
                    FROM pg_roles WHERE rolname=current_user
                    """.trimIndent(),
                ).query(Boolean::class.java)
                .single(),
        ).isTrue()
        clearInvocations(scope)
        val user = login()
        assertThat(http.get("/user", user.access).status).isEqualTo(200)
        assertThat(http.get("/holidays?year=2027", user.access).status).isEqualTo(200)
        assertThat(http.get("/ping").status).isEqualTo(200)
        assertThat(http.post("/auth/logout", """{"refreshToken":"${user.refresh}"}""").status).isEqualTo(204)
        assertThat(backfill.migrateBatch()).isZero()
        verifyNoInteractions(scope)
    }

    @Test
    fun `push registration and queue are owner scoped and old login cannot reclaim a shared device`() {
        val installation = UUID.randomUUID()
        val first = login(installation)
        val other = login(UUID.randomUUID())
        val push = "/devices/push-subscription"
        val target = """{"kind":"FID","target":"synthetic-${UUID.randomUUID()}"}"""
        assertThat(http.put(push, target, first.access).status).isEqualTo(204)
        assertThat(http.put(push, target, other.access).status).isEqualTo(409)
        val created = http.post("/ddays", """{"name":"private","date":"2099-12-31","notificationEnabled":true}""", first.access)
        assertThat(created.status).isEqualTo(201)
        val id = mapper.readTree(created.body).path("id").asString()
        assertThat(jdbc.sql("SELECT count(*) FROM device_push_subscription").query(Long::class.java).single()).isZero()
        assertThat(jdbc.sql("SELECT count(*) FROM dday_push_job").query(Long::class.java).single()).isZero()
        tx.executeWithoutResult {
            jdbc
                .sql("SELECT set_config('app.user_id',:owner,true)")
                .param("owner", first.id.toString())
                .query(String::class.java)
                .single()
            assertThat(jdbc.sql("SELECT count(*) FROM device_push_subscription").query(Long::class.java).single()).isEqualTo(1)
            assertThat(jdbc.sql("SELECT count(*) FROM dday_push_job").query(Long::class.java).single()).isEqualTo(1)
        }
        assertThat(
            http.put("/ddays/$id", """{"name":"private","date":"2099-12-31","notificationEnabled":false}""", first.access).status,
        ).isEqualTo(200)
        val second = login(installation)
        assertThat(http.put(push, target, first.access).status).isEqualTo(409)
        assertThat(http.put(push, target, second.access).status).isEqualTo(204)
        assertThat(http.post("/auth/logout", """{"refreshToken":"${second.refresh}"}""").status).isEqualTo(204)
        tx.executeWithoutResult {
            jdbc
                .sql("SELECT set_config('app.user_id',:owner,true)")
                .param("owner", second.id.toString())
                .query(String::class.java)
                .single()
            assertThat(jdbc.sql("SELECT count(*) FROM device_push_subscription").query(Long::class.java).single()).isZero()
        }
    }

    @Test
    fun `legacy slot date update marks reservation dirty and worker repairs it as runtime role`() {
        val user = login()
        val created = http.post("/ddays", """{"name":"private","date":"2099-12-31","notificationEnabled":true}""", user.access)
        assertThat(created.status).isEqualTo(201)
        val id = UUID.fromString(mapper.readTree(created.body).path("id").asString())

        fun asOwner(action: () -> Unit) {
            tx.executeWithoutResult {
                jdbc
                    .sql("SELECT set_config('app.user_id',:owner,true)")
                    .param("owner", user.id.toString())
                    .query(String::class.java)
                    .single()
                action()
            }
        }
        asOwner {
            assertThat(
                jdbc
                    .sql("SELECT recalculate_from IS NULL FROM dday_push_job WHERE dday_id=:id")
                    .param("id", id)
                    .query(Boolean::class.java)
                    .single(),
            ).isTrue()
            // V17-compatible SQL, with no knowledge of the push queue.
            assertThat(
                jdbc
                    .sql("UPDATE dday SET target_date=DATE '2099-12-30' WHERE id=:id")
                    .param("id", id)
                    .update(),
            ).isEqualTo(1)
            assertThat(
                jdbc
                    .sql("SELECT recalculate_from IS NOT NULL FROM dday_push_job WHERE dday_id=:id")
                    .param("id", id)
                    .query(Boolean::class.java)
                    .single(),
            ).isTrue()
        }
        assertThat(pushDelivery.claim(user.id, id)).isEmpty()
        asOwner {
            assertThat(
                jdbc
                    .sql("SELECT occurrence_date FROM dday_push_job WHERE dday_id=:id")
                    .param("id", id)
                    .query(LocalDate::class.java)
                    .single(),
            ).isEqualTo(LocalDate.of(2099, 12, 30))
            assertThat(
                jdbc
                    .sql("SELECT recalculate_from IS NULL FROM dday_push_job WHERE dday_id=:id")
                    .param("id", id)
                    .query(Boolean::class.java)
                    .single(),
            ).isTrue()
        }
    }

    @Test
    fun `HTTP D-Day and schedule endpoints work as the restricted runtime role under RLS`() {
        val owner = login()
        val other = login()
        val ownerDday = create(owner)
        val otherDday = create(other)
        assertThat(http.get("/ddays", owner.access).body).contains(ownerDday.toString()).doesNotContain(otherDday.toString())
        assertThat(http.get("/schedules?year=2027&month=1", owner.access).body)
            .contains(ownerDday.toString())
            .doesNotContain(otherDday.toString())
        assertThat(http.get("/ddays/$ownerDday", other.access).status).isEqualTo(404)
        assertThat(http.patch("/ddays/$ownerDday", EVENT, other.access).status).isEqualTo(404)
        assertThat(http.delete("/ddays/$ownerDday", other.access).status).isEqualTo(404)
        assertThat(http.get("/ddays/$ownerDday", owner.access).status).isEqualTo(200)
        assertThat(http.put("/ddays/$ownerDday", EVENT, owner.access).status).isEqualTo(200)
        assertThat(http.delete("/ddays/$ownerDday", owner.access).status).isEqualTo(204)
        assertThat(http.get("/ddays", other.access).body).contains(otherDday.toString())
        assertThat(http.get("/ddays").status).isEqualTo(401)
        assertThat(http.get("/ddays", "test-rls-admin").status).isEqualTo(401)
        assertThat(http.get("/schedules?year=2027&month=1").status).isEqualTo(401)
        assertThat(http.get("/holidays?year=2027").status).isEqualTo(200)
        assertThat(http.get("/user", other.access).status).isEqualTo(200)
        assertThat(setting()).isEmpty()
    }

    @Test
    fun `notification snapshot binds owner under restricted runtime role`() {
        val owner = login()
        val other = login()
        val date = LocalDate.now(java.time.ZoneId.of("Asia/Seoul")).plusDays(1)
        val first = http.post("/ddays", """{"name":"owner-event","date":"$date","notificationEnabled":true}""", owner.access)
        val second = http.post("/ddays", """{"name":"other-event","date":"$date","notificationEnabled":true}""", other.access)
        assertThat(first.status).isEqualTo(201)
        assertThat(second.status).isEqualTo(201)
        val firstId = mapper.readTree(first.body).path("id").asString()
        val secondId = mapper.readTree(second.body).path("id").asString()
        val snapshot = http.get("/notifications", owner.access)
        assertThat(snapshot.status).isEqualTo(200)
        assertThat(snapshot.body).contains(firstId, "owner-event").doesNotContain(secondId, "other-event")
        assertThat(http.get("/notifications", other.access).body).contains(secondId).doesNotContain(firstId)
        assertThat(http.get("/notifications").status).isEqualTo(401)
        assertThat(setting()).isEmpty()
    }

    @Test
    fun `recurring schedules obey runtime RLS and do not expose another users occurrences`() {
        val owner = login()
        val other = login()
        val body =
            """{"name":"Recurring","date":"2027-01-01","recurrence":""" +
                """{"frequency":"MONTHLY","dayOfMonth":1}}"""
        val created = http.post("/ddays", body, owner.access)
        assertThat(created.status).isEqualTo(201)
        val id = mapper.readTree(created.body).path("id").asString()
        val own = http.get("/schedules?year=2026&month=12", owner.access)
        assertThat(own.status).isEqualTo(200)
        assertThat(
            mapper
                .readTree(own.body)
                .path("ddays")
                .get(0)
                .path("date")
                .asString(),
        ).isEqualTo("2026-12-01")
        assertThat(mapper.readTree(http.get("/schedules?year=2026&month=12", other.access).body).path("ddays").size()).isZero()
        assertThat(http.patch("/ddays/$id", EVENT, other.access).status).isEqualTo(404)
        assertThat(http.patch("/ddays/$id", EVENT, owner.access).status).isEqualTo(200)
        assertThat(
            mapper
                .readTree(http.get("/ddays/$id", owner.access).body)
                .path("recurrence")
                .path("frequency")
                .asString(),
        ).isEqualTo("MONTHLY")
        assertThat(setting()).isEmpty()
    }

    @Test
    fun `visibility transitions under runtime RLS exclude an entire recurring series but retain owner access`() {
        val owner = login()
        val other = login()
        val created =
            http.post(
                "/ddays",
                """{"name":"Recurring","date":"2027-01-01","recurrence":{"frequency":"MONTHLY","dayOfMonth":1}}""",
                owner.access,
            )
        assertThat(created.status).isEqualTo(201)
        val item = mapper.readTree(created.body)
        val id = item.path("id").asString()
        assertThat(item.path("hidden").asBoolean()).isFalse()
        assertThat(http.patch("/ddays/$id/hide", token = other.access).status).isEqualTo(404)
        assertThat(http.patch("/ddays/$id/show", token = other.access).status).isEqualTo(404)
        val hidden = http.patch("/ddays/$id/hide", token = owner.access)
        assertThat(hidden.status).isEqualTo(204)
        assertThat(hidden.body).isEmpty()
        val detail = mapper.readTree(http.get("/ddays/$id", owner.access).body)
        assertThat(detail.path("hidden").asBoolean()).isTrue()
        assertThat(detail.path("recurrence")).isEqualTo(item.path("recurrence"))
        assertThat(http.patch("/ddays/$id/hide", token = owner.access).status).isEqualTo(204)
        assertThat(mapper.readTree(http.get("/ddays/$id", owner.access).body)).isEqualTo(detail)
        assertThat(mapper.readTree(http.get("/ddays", owner.access).body).path("totalElements").asInt()).isZero()
        assertThat(mapper.readTree(http.get("/ddays?visibility=hidden", owner.access).body).path("totalElements").asInt()).isEqualTo(1)
        assertThat(mapper.readTree(http.get("/ddays?visibility=all", other.access).body).path("totalElements").asInt()).isZero()
        val calendar = "/schedules?year=2026&month=12"
        assertThat(mapper.readTree(http.get(calendar, owner.access).body).path("ddays").size()).isZero()
        val edited = http.put("/ddays/$id", EVENT, owner.access)
        assertThat(edited.status).isEqualTo(200)
        assertThat(mapper.readTree(edited.body).path("hidden").asBoolean()).isTrue()
        assertThat(http.get("/ddays/$id", other.access).status).isEqualTo(404)
        assertThat(http.patch("/ddays/$id/show", token = owner.access).status).isEqualTo(204)
        val shown = mapper.readTree(http.get("/ddays/$id", owner.access).body)
        assertThat(shown.path("hidden").asBoolean()).isFalse()
        assertThat(shown.path("recurrence")).isEqualTo(item.path("recurrence"))
        assertThat(http.patch("/ddays/$id/show", token = owner.access).status).isEqualTo(204)
        assertThat(mapper.readTree(http.get("/ddays/$id", owner.access).body)).isEqualTo(shown)
        assertThat(mapper.readTree(http.get(calendar, owner.access).body).path("ddays").size()).isEqualTo(1)
        assertThat(mapper.readTree(http.get(calendar, other.access).body).path("ddays").size()).isZero()
        assertThat(http.patch("/ddays/$id/hide").status).isEqualTo(401)
        assertThat(http.patch("/ddays/$id/show").status).isEqualTo(401)
        assertThat(http.patch("/ddays/${UUID.randomUUID()}/hide", token = owner.access).status).isEqualTo(404)
        assertThat(http.patch("/ddays/${UUID.randomUUID()}/show", token = owner.access).status).isEqualTo(404)
        assertThat(http.patch("/ddays/$id/toggle", token = owner.access).status).isEqualTo(404)
        assertThat(setting()).isEmpty()
    }

    @Test
    fun `same pooled connection cannot keep user scope after commit or rollback`() {
        val a = login()
        val b = login()
        val aId = create(a)
        val bId = create(b)
        val connectionPid = pid()
        for ((session, id) in listOf(a to aId, b to bId, a to aId)) {
            authenticate(session.id)
            tx.executeWithoutResult { status ->
                assertThat(pid()).isEqualTo(connectionPid)
                assertThat(setting()).isEmpty()
                assertThat(scope.bind()).isEqualTo(session.id)
                assertThat(visible()).containsExactly(id)
                if (session == a) {
                    status.setRollbackOnly()
                }
            }
            SecurityContextHolder.clearContext()
            assertThat(pid()).isEqualTo(connectionPid)
            assertThat(setting()).isEmpty()
            assertThat(visible()).isEmpty()
        }
        authenticate(a.id)
        assertThatThrownBy {
            tx.executeWithoutResult {
                scope.bind()
                check(false) { "synthetic rollback" }
            }
        }.isInstanceOf(IllegalStateException::class.java)
        SecurityContextHolder.clearContext()
        assertThat(pid()).isEqualTo(connectionPid)
        assertThat(setting()).isEmpty()
        assertThat(visible()).isEmpty()
    }

    @Test
    fun `policy filters direct SQL without ownership WHERE and rejects foreign writes`() {
        val a = login()
        val b = login()
        val aId = create(a)
        val bId = create(b)
        authenticate(a.id)
        tx.executeWithoutResult {
            scope.bind()
            assertThat(visible()).containsExactly(aId)
            assertThat(jdbc.sql("UPDATE dday SET target_date = DATE '2027-01-02'").update()).isEqualTo(1)
            assertThat(jdbc.sql("DELETE FROM dday WHERE id = :id").param("id", bId).update()).isZero()
        }
        assertThatThrownBy {
            tx.executeWithoutResult {
                scope.bind()
                jdbc.sql("UPDATE dday SET user_id = :owner").param("owner", b.id).update()
            }
        }.isInstanceOf(DataAccessException::class.java)
        assertThatThrownBy {
            tx.executeWithoutResult {
                scope.bind()
                insertWithoutService(b.id)
            }
        }.isInstanceOf(DataAccessException::class.java)
        SecurityContextHolder.clearContext()
        assertThat(visible()).isEmpty()
        assertThat(jdbc.sql("UPDATE dday SET target_date = DATE '2030-01-01'").update()).isZero()
        assertThat(jdbc.sql("DELETE FROM dday").update()).isZero()
        assertThatThrownBy { insertWithoutService(a.id) }.isInstanceOf(DataAccessException::class.java)
        authenticate(b.id)
        tx.executeWithoutResult {
            scope.bind()
            assertThat(visible()).containsExactly(bId)
            assertThat(jdbc.sql("SELECT target_date FROM dday").query(LocalDate::class.java).single())
                .isEqualTo(LocalDate.parse("2027-01-01"))
            assertThat(jdbc.sql("DELETE FROM dday").update()).isEqualTo(1)
        }
        authenticate(a.id)
        tx.executeWithoutResult {
            scope.bind()
            assertThat(visible()).containsExactly(aId)
        }
    }

    @Test
    fun `scope requires authenticated UUID in a transaction and nested REQUIRED uses the existing connection`() {
        val owner = login()
        val other = login()
        val id = create(owner)
        create(other)
        tx.executeWithoutResult {
            assertThatThrownBy { scope.bind() }.isInstanceOf(AuthenticationRequiredException::class.java)
            authenticate(owner.id, "ROLE_ADMIN")
            assertThatThrownBy { scope.bind() }.isInstanceOf(AuthenticationRequiredException::class.java)
            authenticate(owner.id.toString())
            assertThatThrownBy { scope.bind() }.isInstanceOf(AuthenticationRequiredException::class.java)
            assertThat(setting()).isEmpty()
        }
        authenticate(owner.id)
        assertThatThrownBy { scope.bind() }.isInstanceOf(IllegalStateException::class.java)
        val readOnly = TransactionTemplate(tx.transactionManager!!).also { it.isReadOnly = true }
        readOnly.executeWithoutResult {
            val before = pid()
            assertThat(ddays.listOwnedBetween(LocalDate.parse("2027-01-01"), LocalDate.parse("2027-01-31")).map { it.id })
                .containsExactly(id)
            assertThat(pid()).isEqualTo(before)
            assertThat(setting()).isEqualTo(owner.id.toString())
            assertThat(scope.bind()).isEqualTo(owner.id)
            authenticate(other.id)
            assertThatThrownBy { scope.bind() }.isInstanceOf(AuthenticationRequiredException::class.java)
        }
        SecurityContextHolder.clearContext()
        assertThat(setting()).isEmpty()
        assertThat(visible()).isEmpty()
    }

    @Test
    fun `account DELETE RLS restricts raw SQL and HTTP withdrawal to the authenticated owner`() {
        val owner = login()
        val other = login()
        val ownerDday = create(owner)
        val otherDday = create(other)
        val body = """{"provider":"google","token":"${owner.subject}"}"""
        val wrong = """{"provider":"google","token":"${other.subject}"}"""

        assertThat(
            jdbc
                .sql(
                    """
                    SELECT has_table_privilege(current_user,'app_user','DELETE')
                        AND NOT has_table_privilege(current_user,'app_user','UPDATE')
                        AND has_column_privilege(current_user,'app_user','email','UPDATE')
                        AND has_column_privilege(current_user,'app_user','nickname','UPDATE')
                        AND NOT has_column_privilege(current_user,'app_user','id','UPDATE')
                        AND NOT has_column_privilege(current_user,'app_user','created_at','UPDATE')
                    """.trimIndent(),
                ).query(Boolean::class.java)
                .single(),
        ).isTrue()
        assertThat(jdbc.sql("DELETE FROM app_user").update()).isZero()
        assertThatThrownBy { jdbc.sql("UPDATE app_user SET id=id").update() }.isInstanceOf(DataAccessException::class.java)
        assertThatThrownBy { jdbc.sql("UPDATE app_user SET created_at=created_at").update() }.isInstanceOf(DataAccessException::class.java)

        authenticate(owner.id)
        tx.executeWithoutResult { status ->
            scope.bind()
            // Auth SELECT is intentionally not owner-restricted, but DELETE must also pass its own policy.
            assertThat(jdbc.sql("SELECT id FROM app_user").query(UUID::class.java).list()).containsExactlyInAnyOrder(owner.id, other.id)
            assertThat(jdbc.sql("DELETE FROM app_user WHERE id=:id").param("id", other.id).update()).isZero()
            assertThat(jdbc.sql("DELETE FROM app_user RETURNING id").query(UUID::class.java).list()).containsExactly(owner.id)
            assertThat(jdbc.sql("SELECT id FROM app_user").query(UUID::class.java).list()).containsExactly(other.id)
            assertThat(visible()).isEmpty()
            status.setRollbackOnly()
        }
        SecurityContextHolder.clearContext()
        assertThat(setting()).isEmpty()
        assertThat(jdbc.sql("DELETE FROM app_user").update()).isZero()
        assertThatThrownBy {
            tx.executeWithoutResult {
                jdbc.sql("SELECT set_config('app.user_id','invalid',true)").query(String::class.java).single()
                jdbc.sql("DELETE FROM app_user").update()
            }
        }.isInstanceOf(DataAccessException::class.java)

        // Existing pre-auth login/profile update and refresh obtain user row locks with only profile-column UPDATE.
        val relogin = http.post("/auth/oauth/google", oauthLoginJson(owner.subject, "updated@example.invalid", "Updated"))
        assertThat(relogin.status).isEqualTo(200)
        assertThat(
            mapper
                .readTree(relogin.body)
                .path("user")
                .path("id")
                .asString(),
        ).isEqualTo(owner.id.toString())
        assertThat(http.post("/auth/refresh", """{"refreshToken":"${owner.refresh}"}""").status).isEqualTo(200)
        assertThat(http.get("/user", owner.access).body).contains("Updated")
        assertThat(http.deleteJson("/user", wrong, owner.access).status).isEqualTo(401)
        assertThat(http.get("/ddays/$ownerDday", owner.access).status).isEqualTo(200)
        assertThat(http.deleteJson("/user", body, owner.access).status).isEqualTo(204)
        assertThat(http.get("/ddays/$ownerDday", owner.access).status).isEqualTo(401)
        assertThat(http.get("/ddays/$otherDday", other.access).status).isEqualTo(200)
        assertThat(setting()).isEmpty()
        assertThat(jdbc.sql("DELETE FROM app_user").update()).isZero()
        fixture.admin { statement ->
            for (table in listOf("dday", "social_account", "login_session", "login_log", "refresh_token", "account_device")) {
                statement.executeQuery("SELECT count(*) FROM $schema.$table WHERE user_id = '${owner.id}'").use {
                    assertThat(it.next()).isTrue()
                    assertThat(it.getLong(1)).isZero()
                }
            }
        }
    }

    @Test
    fun `missing context cannot expose legacy rows or permit runtime policy bypass`() {
        val owner = login()
        fixture.admin { statement ->
            statement.executeUpdate(
                """INSERT INTO $schema.dday(id,user_id,name,target_date,created_at,updated_at)
                    VALUES ('${UUID.randomUUID()}','${owner.id}','legacy fixture',now(),now(),now())""",
            )
        }
        assertThat(backfill.migrateBatch()).isZero()
        assertThat(visible()).isEmpty()
        assertThatThrownBy {
            jdbc
                .sql(
                    "ALTER TABLE dday DISABLE ROW LEVEL SECURITY",
                ).update()
        }.isInstanceOf(DataAccessException::class.java)
        assertThatThrownBy {
            tx.executeWithoutResult {
                jdbc.sql("SET LOCAL row_security = off").update()
                visible()
            }
        }.isInstanceOf(DataAccessException::class.java)
        fixture.admin { statement ->
            statement.executeQuery("SELECT count(*) FROM $schema.dday WHERE name_format=0").use {
                assertThat(it.next()).isTrue()
                assertThat(it.getLong(1)).isEqualTo(1)
            }
        }
    }

    @Test
    fun `tags and assignments preserve ownership with runtime RLS grants and composite FKs`() {
        val owner = login()
        val other = login()
        val ownDday = create(owner)
        val otherDday = create(other)
        val ownTag = createTag(owner, "personal")
        val otherTag = createTag(other, "personal")
        assertThat(http.get("/dday-tags", owner.access).body).contains(ownTag.toString()).doesNotContain(otherTag.toString())
        assertThat(http.get("/dday-tags").status).isEqualTo(401)
        assertThat(http.get("/ddays/$ownDday/tags", other.access).status).isEqualTo(404)
        assertThat(http.patch("/dday-tags/$ownTag", """{"color":"#000000"}""", other.access).status).isEqualTo(404)
        assertThat(http.delete("/dday-tags/$ownTag", other.access).status).isEqualTo(404)
        assertThat(http.put("/ddays/$ownDday/tags", """{"tagIds":["$ownTag"]}""", owner.access).status).isEqualTo(200)
        assertThat(http.put("/ddays/$otherDday/tags", """{"tagIds":["$otherTag"]}""", other.access).status).isEqualTo(200)
        assertThat(http.put("/ddays/$ownDday/tags", """{"tagIds":["$otherTag"]}""", owner.access).status).isEqualTo(404)
        assertThat(http.get("/ddays/$ownDday/tags", owner.access).body).contains(ownTag.toString())
        assertThat(mapper.readTree(http.get("/ddays?tagId=$otherTag", owner.access).body).path("totalElements").asInt()).isZero()

        assertThat(jdbc.sql("SELECT id FROM dday_tag").query(UUID::class.java).list()).isEmpty()
        assertThat(jdbc.sql("SELECT tag_id FROM dday_tag_assignment").query(UUID::class.java).list()).isEmpty()
        assertThat(jdbc.sql("UPDATE dday_tag SET color='#000000'").update()).isZero()
        assertThat(jdbc.sql("DELETE FROM dday_tag").update()).isZero()
        assertThat(jdbc.sql("DELETE FROM dday_tag_assignment").update()).isZero()
        assertThatThrownBy {
            jdbc.sql("UPDATE dday_tag_index_key SET key_marker=key_marker").update()
        }.isInstanceOf(DataAccessException::class.java)
        assertThatThrownBy { jdbc.sql("DELETE FROM dday_tag_index_key").update() }.isInstanceOf(DataAccessException::class.java)
        assertThatThrownBy { jdbc.sql("TRUNCATE dday_tag_index_key").update() }.isInstanceOf(DataAccessException::class.java)
        val key = DdayTagNameIndex.fromKey("cd".repeat(32))
        verifyTagNameIndexKey(dataSource, key.keyMarker())
        assertThatThrownBy { verifyTagNameIndexKey(dataSource, DdayTagNameIndex.fromKey("ef".repeat(32)).keyMarker()) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("does not match")
        verifyTagNameIndexKey(dataSource, key.keyMarker())
        assertThatThrownBy {
            jdbc
                .sql(
                    "INSERT INTO dday_tag (id,user_id,name_ciphertext,name_hash,color) VALUES (:i,:u,'fixture',decode(repeat('11',32),'hex'),'#ABCDEF')",
                ).param("i", UUID.randomUUID())
                .param("u", owner.id)
                .update()
        }.isInstanceOf(DataAccessException::class.java)
        assertThatThrownBy { jdbc.sql("UPDATE dday_tag SET user_id=user_id").update() }.isInstanceOf(DataAccessException::class.java)
        assertThatThrownBy {
            jdbc
                .sql(
                    "UPDATE dday_tag_assignment SET tag_id=tag_id",
                ).update()
        }.isInstanceOf(DataAccessException::class.java)
        assertThatThrownBy { jdbc.sql("TRUNCATE dday_tag_assignment").update() }.isInstanceOf(DataAccessException::class.java)

        authenticate(owner.id)
        tx.executeWithoutResult {
            scope.bind()
            assertThat(jdbc.sql("SELECT id FROM dday_tag").query(UUID::class.java).list()).containsExactly(ownTag)
            assertThat(jdbc.sql("SELECT tag_id FROM dday_tag_assignment").query(UUID::class.java).list()).containsExactly(ownTag)
            assertThat(jdbc.sql("UPDATE dday_tag SET color='#123456'").update()).isEqualTo(1)
        }
        assertThatThrownBy {
            tx.executeWithoutResult {
                scope.bind()
                jdbc
                    .sql("INSERT INTO dday_tag_assignment (user_id,dday_id,tag_id) VALUES (:o,:d,:t)")
                    .param("o", owner.id)
                    .param("d", ownDday)
                    .param("t", otherTag)
                    .update()
            }
        }.isInstanceOf(DataAccessException::class.java)
        assertThatThrownBy {
            tx.executeWithoutResult {
                scope.bind()
                jdbc
                    .sql("INSERT INTO dday_tag_assignment (user_id,dday_id,tag_id) VALUES (:o,:d,:t)")
                    .param("o", owner.id)
                    .param("d", otherDday)
                    .param("t", ownTag)
                    .update()
            }
        }.isInstanceOf(DataAccessException::class.java)
        assertThatThrownBy {
            tx.executeWithoutResult {
                scope.bind()
                jdbc
                    .sql(
                        "INSERT INTO dday_tag (id,user_id,name_ciphertext,name_hash,color) VALUES (:i,:u,'fixture',decode(repeat('11',32),'hex'),'#ABCDEF')",
                    ).param("i", UUID.randomUUID())
                    .param("u", other.id)
                    .update()
            }
        }.isInstanceOf(DataAccessException::class.java)
        SecurityContextHolder.clearContext()
        assertThat(setting()).isEmpty()
        assertThat(jdbc.sql("SELECT id FROM dday_tag").query(UUID::class.java).list()).isEmpty()

        // Tag deletion cascades links, not the D-Day. Account withdrawal cascades both, only for the owner.
        assertThat(http.delete("/dday-tags/$ownTag", owner.access).status).isEqualTo(204)
        assertThat(mapper.readTree(http.get("/ddays/$ownDday/tags", owner.access).body).size()).isZero()
        assertThat(http.get("/ddays/$ownDday", owner.access).status).isEqualTo(200)
        val replacement = createTag(owner, "replacement")
        assertThat(http.put("/ddays/$ownDday/tags", """{"tagIds":["$replacement"]}""", owner.access).status).isEqualTo(200)
        assertThat(http.deleteJson("/user", """{"provider":"google","token":"${owner.subject}"}""", owner.access).status)
            .isEqualTo(204)
        assertThat(http.get("/dday-tags", owner.access).status).isEqualTo(401)
        assertThat(http.get("/ddays/$otherDday/tags", other.access).body).contains(otherTag.toString())
        fixture.admin { statement ->
            for (table in listOf("dday_tag", "dday_tag_assignment")) {
                statement.executeQuery("SELECT count(*) FROM $schema.$table WHERE user_id = '${owner.id}'").use {
                    assertThat(it.next()).isTrue()
                    assertThat(it.getLong(1)).isZero()
                }
            }
        }
    }

    private fun createTag(
        session: Session,
        name: String,
    ): UUID {
        val result = http.post("/dday-tags", """{"name":"$name","color":"#abc123"}""", session.access)
        assertThat(result.status).isEqualTo(201)
        assertThat(mapper.readTree(result.body).path("color").asString()).isEqualTo("#ABC123")
        return UUID.fromString(mapper.readTree(result.body).path("id").asString())
    }

    private fun login(installation: UUID? = null): Session {
        val subject = UUID.randomUUID().toString()
        val body =
            oauthLoginJson(subject).let {
                if (installation == null) it else it.dropLast(1) + """, "device":{"installationId":"$installation","platform":"WEB"}}"""
            }
        val result = http.post("/auth/oauth/google", body)
        assertThat(result.status).isEqualTo(200)
        val node = mapper.readTree(result.body)
        return Session(
            UUID.fromString(node.path("user").path("id").asString()),
            subject,
            node.path("accessToken").asString(),
            node.path("refreshToken").asString(),
        )
    }

    private fun create(session: Session): UUID {
        val result = http.post("/ddays", EVENT, session.access)
        assertThat(result.status).isEqualTo(201)
        return UUID.fromString(mapper.readTree(result.body).path("id").asString())
    }

    private fun authenticate(
        principal: Any,
        authority: String = "ROLE_USER",
    ) {
        val context = SecurityContextHolder.createEmptyContext()
        context.authentication =
            UsernamePasswordAuthenticationToken.authenticated(principal, null, listOf(SimpleGrantedAuthority(authority)))
        SecurityContextHolder.setContext(context)
    }

    private fun insertWithoutService(owner: UUID): Int =
        jdbc
            .sql(
                """
                INSERT INTO dday(id,user_id,name,target_date,created_at,updated_at)
                VALUES (:id,:owner,'synthetic',current_date,now(),now())
                """.trimIndent(),
            ).param("id", UUID.randomUUID())
            .param("owner", owner)
            .update()

    private fun visible(): List<UUID?> = jdbc.sql("SELECT id FROM dday").query(UUID::class.java).list()

    private fun setting(): String = jdbc.sql("SELECT COALESCE(current_setting('app.user_id', true), '')").query(String::class.java).single()

    private fun pid(): Int = jdbc.sql("SELECT pg_backend_pid()").query(Int::class.java).single()

    private data class Session(
        val id: UUID,
        val subject: String,
        val access: String,
        val refresh: String,
    )

    companion object {
        private val fixture by lazy { RlsFixture() }
        private val schema get() = fixture.schema
        private val role get() = fixture.role
        private const val EVENT = """{"name":"Trip","date":"2027-01-01"}"""

        @JvmStatic
        @DynamicPropertySource
        fun databaseProperties(registry: DynamicPropertyRegistry) {
            registry.add("spring.datasource.url") { fixture.jdbcUrl }
            registry.add("spring.datasource.username") { fixture.role }
            registry.add("spring.datasource.password") { fixture.password }
            registry.add("spring.flyway.url") { fixture.jdbcUrl }
            registry.add("spring.flyway.user") { TestPostgres.user }
            registry.add("spring.flyway.password") { TestPostgres.password }
            registry.add("spring.flyway.schemas") { fixture.schema }
            registry.add("spring.flyway.default-schema") { fixture.schema }
        }

        @JvmStatic
        @AfterAll
        fun cleanFixture() {
            fixture.close()
        }
    }
}

private class RlsFixture : AutoCloseable {
    val schema = TestPostgres.schema()
    val role = "tring_app"
    private val migrationRole = "rls_owner_" + UUID.randomUUID().toString().replace("-", "")
    val password = UUID.randomUUID().toString()
    val jdbcUrl = TestPostgres.url + (if ("?" in TestPostgres.url) "&" else "?") + "currentSchema=$schema"

    init {
        TestPostgres.prepareRuntimeRole()
        Flyway
            .configure()
            .dataSource(TestPostgres.url, TestPostgres.user, TestPostgres.password)
            .schemas(schema)
            .defaultSchema(schema)
            .javaMigrations(UtcTimestampMigration())
            .load()
            .migrate()
        admin { statement ->
            statement.execute("ALTER ROLE $role LOGIN PASSWORD '$password'")
            statement.execute("CREATE ROLE $migrationRole NOLOGIN NOSUPERUSER NOBYPASSRLS NOCREATEDB NOCREATEROLE NOREPLICATION NOINHERIT")
            statement.execute("ALTER SCHEMA $schema OWNER TO $migrationRole")
            for (table in listOf(
                "dday",
                "dday_tag",
                "dday_tag_assignment",
                "dday_tag_index_key",
                "device_push_session",
                "device_push_subscription",
                "dday_push_delivery",
                "dday_push_job",
                "holiday",
                "app_user",
                "social_account",
                "device",
                "account_device",
                "login_session",
                "login_log",
                "refresh_token",
                "admin_alert",
                "flyway_schema_history",
            )) {
                statement.execute("ALTER TABLE $schema.$table OWNER TO $migrationRole")
            }
            statement.execute("ALTER TYPE $schema.device_platform OWNER TO $migrationRole")
            for (signature in listOf(
                "register_device_push(UUID,TEXT,VARCHAR)",
                "push_due_jobs()",
                "cleanup_push_deliveries()",
                "invalidate_device_push_session()",
                "mark_push_job_dirty()",
            )) {
                statement.execute("ALTER FUNCTION $schema.$signature OWNER TO $migrationRole")
            }
            statement.execute("GRANT USAGE ON SCHEMA $schema TO $role")
            // Match current DatabaseMigration grants, with command-specific RLS on account DELETE.
            statement.execute("GRANT SELECT, INSERT, UPDATE, DELETE ON $schema.dday, $schema.holiday, $schema.refresh_token TO $role")
            statement.execute("GRANT SELECT, INSERT, DELETE ON $schema.dday_tag, $schema.dday_tag_assignment TO $role")
            statement.execute("GRANT UPDATE (name_ciphertext, name_hash, color) ON $schema.dday_tag TO $role")
            statement.execute("GRANT SELECT, INSERT ON $schema.dday_tag_index_key TO $role")
            statement.execute(
                "GRANT SELECT, INSERT, UPDATE ON $schema.social_account, $schema.device, " +
                    "$schema.account_device, $schema.login_session TO $role",
            )
            statement.execute("GRANT SELECT, INSERT, DELETE ON $schema.app_user TO $role")
            statement.execute("GRANT UPDATE (email, nickname) ON $schema.app_user TO $role")
            statement.execute("GRANT SELECT, INSERT ON $schema.login_log, $schema.admin_alert TO $role")
            statement.execute("GRANT UPDATE (delivery_status, finished_at) ON $schema.admin_alert TO $role")
            statement.execute("GRANT USAGE ON TYPE $schema.device_platform TO $role")
            statement.execute("GRANT SELECT ON $schema.device_push_session TO $role")
            statement.execute("GRANT SELECT, DELETE ON $schema.device_push_subscription TO $role")
            statement.execute("GRANT SELECT, INSERT ON $schema.dday_push_delivery TO $role")
            statement.execute("GRANT UPDATE (state, attempts, claim_id, next_attempt_at) ON $schema.dday_push_delivery TO $role")
            statement.execute("GRANT SELECT, INSERT, DELETE ON $schema.dday_push_job TO $role")
            statement.execute(
                "GRANT UPDATE (occurrence_date, scheduled_at, next_check_at, recalculate_from) ON $schema.dday_push_job TO $role",
            )
            statement.execute("GRANT SELECT ON $schema.flyway_schema_history TO $role")
        }
    }

    fun admin(action: (java.sql.Statement) -> Unit) {
        DriverManager.getConnection(TestPostgres.url, TestPostgres.user, TestPostgres.password).use { connection ->
            connection.createStatement().use(action)
        }
    }

    override fun close() {
        admin {
            it.execute("DROP SCHEMA $schema CASCADE")
            it.execute("ALTER ROLE $role NOLOGIN PASSWORD NULL")
            it.execute("DROP ROLE $migrationRole")
        }
    }
}
