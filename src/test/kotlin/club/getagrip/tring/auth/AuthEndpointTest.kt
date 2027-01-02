package club.getagrip.tring.auth

import club.getagrip.tring.alert.DiscordErrorAlerts
import club.getagrip.tring.alert.ErrorAlertKind
import club.getagrip.tring.dday.DdayService
import club.getagrip.tring.dday.DdayWriteRequest
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.clearInvocations
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["tring.admin.token=test-admin-token"],
)
class AuthEndpointTest(
    @Autowired private val jdbc: JdbcClient,
    @Autowired private val dataSource: DataSource,
    @Autowired private val accessTokens: AccessTokens,
    @Autowired private val authService: AuthService,
    @Autowired private val ddayService: DdayService,
) {
    @field:LocalServerPort
    var port: Int = 0

    @MockitoSpyBean
    lateinit var users: UserRepository

    @MockitoBean
    lateinit var alerts: DiscordErrorAlerts

    @MockitoBean
    lateinit var appleRevocation: AppleAccountRevocation

    @MockitoSpyBean
    lateinit var googleRevocation: GoogleAccountRevocation

    @MockitoBean
    lateinit var kakaoRevocation: KakaoAccountRevocation

    private val http: AuthHttp by lazy { AuthHttp(port) }
    private val mapper = JsonMapper.builder().build()

    @BeforeEach
    fun clear() {
        jdbc.sql("DELETE FROM dday").update()
        jdbc.sql("DELETE FROM refresh_token").update()
        jdbc.sql("DELETE FROM social_account").update()
        jdbc.sql("DELETE FROM app_user").update()
        jdbc.sql("DELETE FROM device").update()
    }

    @Test
    fun `a new provider account creates a user and a session`() {
        val subject = "google-${UUID.randomUUID()}"
        val created = http.post("/auth/oauth/google", oauthLoginJson(subject, "Person@Example.com", "Ada"))
        assertThat(created.status).isEqualTo(200)
        assertThat(created.setCookie).isNull()
        assertThat(created.body).doesNotContain("password")
        val session = mapper.readTree(created.body)
        assertThat(session.path("tokenType").asString()).isEqualTo("Bearer")
        assertThat(session.path("expiresIn").asLong()).isEqualTo(1800)
        assertThat(session.path("user").path("email").asString()).isEqualTo("person@example.com")
        assertThat(session.path("user").path("nickname").asString()).isEqualTo("Ada")
        assertThat(session.path("accessToken").asString().split('.')).hasSize(3)
        Instant.parse(session.path("user").path("createdAt").asString())

        val stored =
            jdbc
                .sql("SELECT provider, provider_user_id FROM social_account")
                .query { rs, _ -> rs.getString("provider") to rs.getString("provider_user_id") }
                .single()
        assertThat(stored).isEqualTo("google" to subject)
        val storedHash = jdbc.sql("SELECT token_hash FROM refresh_token").query(String::class.java).single()
        assertThat(storedHash).hasSize(64)
        assertThat(storedHash).isNotEqualTo(session.path("refreshToken").asString())
        val expiresAt =
            jdbc
                .sql("SELECT expires_at FROM refresh_token")
                .query(OffsetDateTime::class.java)
                .single()
                .toInstant()
        val expected = Instant.now().plus(Duration.ofDays(14))
        assertThat(expiresAt).isBetween(expected.minus(Duration.ofMinutes(2)), expected.plus(Duration.ofMinutes(2)))

        val me = http.get("/user", session.path("accessToken").asString())
        assertThat(me.status).isEqualTo(200)
        val legacy = http.get("/users/me", session.path("accessToken").asString())
        assertThat(legacy.status).isEqualTo(200)
        assertThat(mapper.readTree(legacy.body)).isEqualTo(mapper.readTree(me.body))
        assertThat(http.get("/users/me").status).isEqualTo(401)
        assertThat(http.get("/user").status).isEqualTo(401)

        val profile = mapper.readTree(me.body)
        assertThat(profile.path("email").asString()).isEqualTo("person@example.com")
        assertThat(profile.path("nickname").asString()).isEqualTo("Ada")
        assertThat(profile.path("id").asString()).isEqualTo(session.path("user").path("id").asString())
        assertThat(userColumns()).doesNotContain("password_hash").contains("nickname", "email")
    }

    @Test
    fun `dday and schedule APIs reuse the authenticated ID while profile APIs read current user data`() {
        val owner = session()
        val other = session()
        val ownerId = UUID.fromString(owner.userId)
        clearInvocations(users)
        val body = """{"name":"Trip","date":"2026-05-05"}"""
        val created = http.post("/ddays", body, owner.access)
        assertThat(created.status).isEqualTo(201)
        val id = mapper.readTree(created.body).path("id").asString()
        assertThat(http.get("/ddays", owner.access).status).isEqualTo(200)
        assertThat(http.get("/ddays/$id", owner.access).status).isEqualTo(200)
        assertThat(http.put("/ddays/$id", body, owner.access).status).isEqualTo(200)
        assertThat(http.patch("/ddays/$id", body, owner.access).status).isEqualTo(200)
        val ownedSchedule = http.get("/schedules?year=2026&month=5", owner.access)
        val otherSchedule = http.get("/schedules?year=2026&month=5", other.access)
        assertThat(ownedSchedule.status).isEqualTo(200)
        assertThat(otherSchedule.status).isEqualTo(200)
        assertThat(mapper.readTree(ownedSchedule.body).path("ddays")).hasSize(1)
        assertThat(mapper.readTree(otherSchedule.body).path("ddays")).isEmpty()
        assertThat(http.get("/ddays/$id", other.access).status).isEqualTo(404)
        assertThat(http.delete("/ddays/$id", other.access).status).isEqualTo(404)
        assertThat(http.delete("/ddays/$id", owner.access).status).isEqualTo(204)
        assertThat(http.get("/ddays").status).isEqualTo(401)
        assertThat(http.get("/schedules?year=2026&month=5").status).isEqualTo(401)
        verifyNoInteractions(users)

        jdbc.sql("UPDATE app_user SET nickname = 'Updated' WHERE id = :id").param("id", ownerId).update()
        for (path in listOf("/user", "/users/me")) {
            val profile = http.get(path, owner.access)
            assertThat(profile.status).isEqualTo(200)
            assertThat(mapper.readTree(profile.body).path("nickname").asString()).isEqualTo("Updated")
        }
        verify(users, times(2)).findById(ownerId)
    }

    @Test
    fun `current user ID requires authenticated user authority and a UUID principal`() {
        val id = UUID.randomUUID()
        val context = SecurityContextHolder.createEmptyContext()
        SecurityContextHolder.setContext(context)
        try {
            assertThatThrownBy { authService.currentUserId() }.isInstanceOf(AuthenticationRequiredException::class.java)
            context.authentication = UsernamePasswordAuthenticationToken.unauthenticated(id, null)
            assertThatThrownBy { authService.currentUserId() }.isInstanceOf(AuthenticationRequiredException::class.java)
            context.authentication =
                UsernamePasswordAuthenticationToken.authenticated(id, null, listOf(SimpleGrantedAuthority("ROLE_ADMIN")))
            assertThatThrownBy { authService.currentUserId() }.isInstanceOf(AuthenticationRequiredException::class.java)
            context.authentication =
                UsernamePasswordAuthenticationToken.authenticated("anonymous", null, listOf(SimpleGrantedAuthority("ROLE_USER")))
            assertThatThrownBy { authService.currentUserId() }.isInstanceOf(AuthenticationRequiredException::class.java)
            context.authentication =
                UsernamePasswordAuthenticationToken.authenticated(id, null, listOf(SimpleGrantedAuthority("ROLE_USER")))
            assertThat(authService.currentUserId()).isEqualTo(id)
            verifyNoInteractions(users)
        } finally {
            SecurityContextHolder.clearContext()
        }
    }

    @Test
    fun `a D-Day create racing a completed withdrawal is rejected without a profile lookup`() {
        val owner = session()
        val authenticated = checkNotNull(authService.authenticateIdentity(owner.access))
        jdbc.sql("DELETE FROM app_user WHERE id = :id").param("id", authenticated.userId).update()
        clearInvocations(users)
        // Reproduce the interleaving after an access token has passed the authentication filter.
        val context = SecurityContextHolder.createEmptyContext()
        context.authentication =
            UsernamePasswordAuthenticationToken
                .authenticated(
                    authenticated.userId,
                    null,
                    listOf(SimpleGrantedAuthority("ROLE_USER")),
                ).also { it.details = authenticated.sessionId }
        SecurityContextHolder.setContext(context)
        try {
            assertThatThrownBy {
                ddayService.create(DdayWriteRequest(name = "Trip", date = LocalDate.parse("2026-05-05")))
            }.isInstanceOf(AuthenticationRequiredException::class.java)
            assertThat(count("dday")).isZero()
            verifyNoInteractions(users)
        } finally {
            SecurityContextHolder.clearContext()
        }
    }

    @Test
    fun `an unrelated D-Day foreign key failure remains a sanitized server error`() {
        val owner = session()
        jdbc.sql("CREATE TABLE fixture_other_owner (id UUID PRIMARY KEY)").update()
        jdbc.sql("ALTER TABLE dday ADD CONSTRAINT fixture_other_fk FOREIGN KEY (user_id) REFERENCES fixture_other_owner(id)").update()
        try {
            clearInvocations(users)
            val result = http.post("/ddays", """{"name":"Trip","date":"2026-05-05"}""", owner.access)
            assertThat(result.status).isEqualTo(500)
            assertThat(mapper.readTree(result.body).path("code").asString()).isEqualTo("INTERNAL_SERVER_ERROR")
            assertThat(result.body).doesNotContain("fixture_other_fk")
            assertThat(count("dday")).isZero()
            verifyNoInteractions(users)
        } finally {
            jdbc.sql("ALTER TABLE dday DROP CONSTRAINT fixture_other_fk").update()
            jdbc.sql("DROP TABLE fixture_other_owner").update()
        }
    }

    @Test
    fun `withdrawal purges owned rows and all sessions but preserves another account on the same device`() {
        val subject = UUID.randomUUID().toString()
        val otherSubject = UUID.randomUUID().toString()
        val installation = UUID.randomUUID()

        fun login(id: String): Session =
            open(
                http.post(
                    "/auth/oauth/google",
                    oauthLoginJson(id).dropLast(1) + """, "device":{"installationId":"$installation","platform":"WEB"}}""",
                ),
            )
        val first = login(subject)
        val second = login(subject)
        val other = login(otherSubject)
        val reauth = """{"provider":"google","token":"$subject"}"""
        val foreign = """{"provider":"google","token":"$otherSubject"}"""
        assertThat(http.deleteJson("/user", reauth).status).isEqualTo(401)
        assertThat(http.deleteJson("/user", foreign, first.access).status).isEqualTo(401)
        assertThat(http.deleteJson("/users/me", reauth, first.access).status).isEqualTo(405)
        assertThat(http.get("/user", first.access).status).isEqualTo(200)

        assertThat(http.post("/ddays", """{"name":"private","date":"2027-01-01"}""", first.access).status).isEqualTo(201)
        assertThat(http.post("/ddays", """{"name":"other","date":"2027-01-01"}""", other.access).status).isEqualTo(201)
        val deleted = http.deleteJson("/user", reauth, first.access)
        assertThat(deleted.status).isEqualTo(204)
        assertThat(deleted.oauthRevocationStatus).isEqualTo("client_action_required")
        assertThat(deleted.body).isEmpty()
        verifyNoInteractions(appleRevocation, kakaoRevocation)
        for (table in listOf("app_user", "social_account", "dday", "login_session", "login_log", "account_device", "refresh_token")) {
            assertThat(count(table)).describedAs(table).isEqualTo(1)
        }
        assertThat(count("device")).isEqualTo(1)
        for (deleted in listOf(first, second)) {
            assertThat(http.get("/user", deleted.access).status).isEqualTo(401)
            assertThat(http.get("/users/me", deleted.access).status).isEqualTo(401)
            assertThat(http.get("/ddays", deleted.access).status).isEqualTo(401)
            assertThat(http.post("/auth/refresh", token(deleted.refresh)).status).isEqualTo(401)
        }
        assertThat(http.deleteJson("/user", reauth, first.access).status).isEqualTo(401)
        assertThat(http.get("/user", other.access).status).isEqualTo(200)
        assertThat(http.get("/ddays", other.access).body).contains("other")
        val recreated = login(subject)
        assertThat(recreated.userId).isNotEqualTo(first.userId)
        assertThat(http.get("/ddays", recreated.access).body).doesNotContain("private")
        assertThat(count("dday")).isEqualTo(1)
    }

    @Test
    fun `Google code preflight rejects wrong account and postcommit revokes without holding a transaction`() {
        val subject = UUID.randomUUID().toString()
        val session = session(subject = subject)
        val body = """{"provider":"google","token":"$subject","googleAuthorizationCode":"fresh-code"}"""
        org.mockito.Mockito
            .doThrow(InvalidOAuthTokenException())
            .`when`(googleRevocation)
            .prepare(subject, "fresh-code")
        assertThat(http.deleteJson("/user", body, session.access).status).isEqualTo(401)
        assertThat(http.get("/user", session.access).status).isEqualTo(200)
        assertThat(http.post("/ddays", """{"name":"Trip","date":"2027-01-01"}""", session.access).status).isEqualTo(201)
        org.mockito.Mockito
            .doAnswer {
                assertThat(
                    org.springframework.transaction.support.TransactionSynchronizationManager
                        .isActualTransactionActive(),
                ).isFalse()
                assertThat(count("app_user")).isEqualTo(1)
                PreparedOAuthRevocation {
                    assertThat(
                        org.springframework.transaction.support.TransactionSynchronizationManager
                            .isActualTransactionActive(),
                    ).isFalse()
                    for (table in listOf("app_user", "dday", "social_account", "login_session", "refresh_token")) {
                        assertThat(count(table)).isZero()
                    }
                    OAuthRevocationStatus.REVOKED
                }
            }.`when`(googleRevocation)
            .prepare(subject, "fresh-code")
        val result = http.deleteJson("/user", body, session.access)
        assertThat(result.status).isEqualTo(204)
        assertThat(result.oauthRevocationStatus).isEqualTo("revoked")
        assertThat(http.get("/user", session.access).status).isEqualTo(401)
        verifyNoInteractions(appleRevocation, kakaoRevocation)
    }

    @Test
    fun `Google local delete failure never revokes and provider refusal does not retain account`() {
        val subject = UUID.randomUUID().toString()
        val session = session(subject = subject)
        val body = """{"provider":"google","token":"$subject","googleAuthorizationCode":"fresh-code"}"""
        val prepared = org.mockito.Mockito.mock(PreparedOAuthRevocation::class.java)
        org.mockito.Mockito
            .doReturn(prepared)
            .`when`(googleRevocation)
            .prepare(subject, "fresh-code")
        org.mockito.Mockito
            .doReturn(0)
            .`when`(users)
            .delete(UUID.fromString(session.userId))
        assertThat(http.deleteJson("/user", body, session.access).status).isEqualTo(500)
        verifyNoInteractions(prepared)
        assertThat(http.get("/user", session.access).status).isEqualTo(200)
        org.mockito.Mockito
            .doCallRealMethod()
            .`when`(users)
            .delete(UUID.fromString(session.userId))
        org.mockito.Mockito
            .doReturn(manualRevocation())
            .`when`(googleRevocation)
            .prepare(subject, "fresh-code")
        val result = http.deleteJson("/user", body, session.access)
        assertThat(result.status).isEqualTo(204)
        assertThat(result.oauthRevocationStatus).isEqualTo("manual_action_required")
        assertThat(count("app_user")).isZero()
        verifyNoInteractions(appleRevocation, kakaoRevocation)
    }

    @Test
    fun `Apple missing code or failed revocation does not retain a verified account`() {
        val missingSubject = UUID.randomUUID().toString()
        val missing = session(provider = "apple", subject = missingSubject)
        org.mockito.Mockito
            .`when`(appleRevocation.prepare(missingSubject, null))
            .thenReturn(manualRevocation())
        val missingResult = http.deleteJson("/user", """{"provider":"apple","token":"$missingSubject"}""", missing.access)
        assertThat(missingResult.status).isEqualTo(204)
        assertThat(missingResult.oauthRevocationStatus).isEqualTo("manual_action_required")
        assertThat(http.get("/user", missing.access).status).isEqualTo(401)

        val subject = UUID.randomUUID().toString()
        val session = session(provider = "apple", subject = subject)
        val withCode = """{"provider":"apple","token":"$subject","appleAuthorizationCode":"fresh-code"}"""
        assertThat(http.post("/ddays", """{"name":"Trip","date":"2027-01-01"}""", session.access).status).isEqualTo(201)
        org.mockito.Mockito.`when`(appleRevocation.prepare(subject, "fresh-code")).thenReturn(
            PreparedOAuthRevocation {
                assertThat(
                    org.springframework.transaction.support.TransactionSynchronizationManager
                        .isActualTransactionActive(),
                ).isFalse()
                assertThat(count("app_user")).isZero()
                assertThat(count("dday")).isZero()
                assertThat(count("login_session")).isZero()
                throw IllegalStateException("synthetic-provider-adapter-failure")
            },
        )
        val result = http.deleteJson("/user", withCode, session.access)
        assertThat(result.status).isEqualTo(204)
        assertThat(result.oauthRevocationStatus).isEqualTo("manual_action_required")
        assertThat(result.body).isEmpty()
        assertThat(http.get("/user", session.access).status).isEqualTo(401)
    }

    @Test
    fun `Apple mismatched preflight rejects and local delete failure never revokes`() {
        val subject = UUID.randomUUID().toString()
        val session = session(provider = "apple", subject = subject)
        val body = """{"provider":"apple","token":"$subject","appleAuthorizationCode":"fresh-code"}"""
        org.mockito.Mockito
            .`when`(appleRevocation.prepare(subject, "fresh-code"))
            .thenThrow(InvalidOAuthTokenException())
        assertThat(http.deleteJson("/user", body, session.access).status).isEqualTo(401)
        assertThat(http.get("/user", session.access).status).isEqualTo(200)
        val prepared = org.mockito.Mockito.mock(PreparedOAuthRevocation::class.java)
        org.mockito.Mockito
            .doReturn(prepared)
            .`when`(appleRevocation)
            .prepare(subject, "fresh-code")
        org.mockito.Mockito
            .doReturn(0)
            .`when`(users)
            .delete(UUID.fromString(session.userId))
        assertThat(http.deleteJson("/user", body, session.access).status).isEqualTo(500)
        verifyNoInteractions(prepared)
        assertThat(http.get("/user", session.access).status).isEqualTo(200)
        assertThat(count("app_user")).isEqualTo(1)
    }

    @Test
    fun `refresh racing postcommit Apple revocation cannot mint usable credentials`() {
        val subject = UUID.randomUUID().toString()
        val first = session(provider = "apple", subject = subject)
        val second = session(provider = "apple", subject = subject)
        val body = """{"provider":"apple","token":"$subject","appleAuthorizationCode":"fresh-code"}"""
        val revoking = CountDownLatch(1)
        val release = CountDownLatch(1)
        org.mockito.Mockito.`when`(appleRevocation.prepare(subject, "fresh-code")).thenReturn(
            PreparedOAuthRevocation {
                revoking.countDown()
                assertThat(release.await(5, TimeUnit.SECONDS)).isTrue()
                OAuthRevocationStatus.MANUAL_ACTION_REQUIRED
            },
        )
        Executors.newFixedThreadPool(2).use { executor ->
            val withdrawal = executor.submit<HttpResult> { http.deleteJson("/user", body, first.access) }
            try {
                assertThat(revoking.await(5, TimeUnit.SECONDS)).isTrue()
                val refresh = executor.submit<HttpResult> { http.post("/auth/refresh", token(second.refresh)) }
                assertThat(refresh.get(4, TimeUnit.SECONDS).status).isEqualTo(401)
                release.countDown()
                val result = withdrawal.get(15, TimeUnit.SECONDS)
                assertThat(result.status).isEqualTo(204)
                assertThat(result.oauthRevocationStatus).isEqualTo("manual_action_required")
            } finally {
                release.countDown()
            }
        }
        assertThat(http.get("/user", first.access).status).isEqualTo(401)
        assertThat(count("app_user")).isZero()
    }

    @Test
    fun `withdrawal dispatches only verified stored provider and rejects wrong provider or subject`() {
        for ((provider, status) in listOf(
            "kakao" to OAuthRevocationStatus.REVOKED,
            "naver" to OAuthRevocationStatus.NOT_ATTEMPTED,
            "apple" to OAuthRevocationStatus.REVOKED,
        )) {
            val subject = UUID.randomUUID().toString()
            val session = session(provider = provider, subject = subject)
            val proof = """{"provider":"$provider","token":"$subject","appleAuthorizationCode":"fresh-code"}"""
            val wrong = """{"provider":"google","token":"$subject"}"""
            assertThat(http.deleteJson("/user", wrong, session.access).status).isEqualTo(401)
            assertThat(
                http.deleteJson("/user", """{"provider":"$provider","token":"other-subject"}""", session.access).status,
            ).isEqualTo(401)
            val action = PreparedOAuthRevocation { status }
            when (provider) {
                "kakao" -> {
                    org.mockito.Mockito
                        .`when`(kakaoRevocation.prepare(subject, subject))
                        .thenReturn(action)
                }

                "apple" -> {
                    org.mockito.Mockito
                        .`when`(appleRevocation.prepare(subject, "fresh-code"))
                        .thenReturn(action)
                }
            }
            val deleted = http.deleteJson("/user", proof, session.access)
            assertThat(deleted.status).isEqualTo(204)
            assertThat(deleted.oauthRevocationStatus).isEqualTo(status.headerValue)
            assertThat(http.get("/user", session.access).status).isEqualTo(401)
        }
    }

    @Test
    fun `concurrent refresh and withdrawal never leave usable credentials`() {
        val subject = UUID.randomUUID().toString()
        val first = session(subject = subject)
        val second = session(subject = subject)
        val reauth = """{"provider":"google","token":"$subject"}"""
        val barrier = CyclicBarrier(2)
        Executors.newFixedThreadPool(2).use { executor ->
            val refresh =
                executor.submit<HttpResult> {
                    barrier.await(10, TimeUnit.SECONDS)
                    http.post("/auth/refresh", token(second.refresh))
                }
            val deletion =
                executor.submit<HttpResult> {
                    barrier.await(10, TimeUnit.SECONDS)
                    http.deleteJson("/user", reauth, first.access)
                }
            assertThat(deletion.get(15, TimeUnit.SECONDS).status).isEqualTo(204)
            val result = refresh.get(15, TimeUnit.SECONDS)
            assertThat(result.status).isIn(200, 401)
            if (result.status == 200) {
                val rotated = open(result)
                assertThat(http.get("/user", rotated.access).status).isEqualTo(401)
                assertThat(http.post("/auth/refresh", token(rotated.refresh)).status).isEqualTo(401)
            }
        }
        assertThat(count("app_user")).isZero()
        assertThat(count("refresh_token")).isZero()
        assertThat(count("login_session")).isZero()
    }

    @Test
    fun `failed database deletion rolls back owned data`() {
        val subject = UUID.randomUUID().toString()
        val session = session(subject = subject)
        jdbc
            .sql(
                "CREATE FUNCTION reject_account_delete() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'synthetic failure'; END; $$",
            ).update()
        jdbc
            .sql(
                "CREATE TRIGGER reject_account_delete AFTER DELETE ON app_user FOR EACH ROW EXECUTE FUNCTION reject_account_delete()",
            ).update()
        try {
            val result = http.deleteJson("/user", """{"provider":"google","token":"$subject"}""", session.access)
            assertThat(result.status).isEqualTo(500)
            assertThat(result.body).doesNotContain("synthetic failure")
            assertThat(count("app_user")).isEqualTo(1)
            assertThat(count("social_account")).isEqualTo(1)
            assertThat(count("login_session")).isEqualTo(1)
            assertThat(count("login_log")).isEqualTo(1)
            assertThat(count("refresh_token")).isEqualTo(1)
            assertThat(http.get("/user", session.access).status).isEqualTo(200)
        } finally {
            jdbc.sql("DROP TRIGGER reject_account_delete ON app_user").update()
            jdbc.sql("DROP FUNCTION reject_account_delete()").update()
        }
    }

    @Test
    fun `concurrent logout of another session and withdrawal do not retain account data`() {
        val subject = UUID.randomUUID().toString()
        val first = session(subject = subject)
        val second = session(subject = subject)
        val reauth = """{"provider":"google","token":"$subject"}"""
        val barrier = CyclicBarrier(2)
        Executors.newFixedThreadPool(2).use { executor ->
            val logout =
                executor.submit<HttpResult> {
                    barrier.await(10, TimeUnit.SECONDS)
                    http.post("/auth/logout", token(second.refresh))
                }
            val deletion =
                executor.submit<HttpResult> {
                    barrier.await(10, TimeUnit.SECONDS)
                    http.deleteJson("/user", reauth, first.access)
                }
            assertThat(deletion.get(15, TimeUnit.SECONDS).status).isEqualTo(204)
            assertThat(logout.get(15, TimeUnit.SECONDS).status).isEqualTo(204)
        }
        assertThat(count("app_user")).isZero()
        assertThat(count("login_session")).isZero()
    }

    @Test
    fun `concurrent social login cannot restore the deleted account or old data`() {
        val subject = UUID.randomUUID().toString()
        val first = session(subject = subject)
        assertThat(http.post("/ddays", """{"name":"old schedule","date":"2027-01-01"}""", first.access).status).isEqualTo(201)
        val reauth = """{"provider":"google","token":"$subject"}"""
        val barrier = CyclicBarrier(2)
        Executors.newFixedThreadPool(2).use { executor ->
            val login =
                executor.submit<HttpResult> {
                    barrier.await(10, TimeUnit.SECONDS)
                    http.post("/auth/oauth/google", oauthLoginJson(subject))
                }
            val deletion =
                executor.submit<HttpResult> {
                    barrier.await(10, TimeUnit.SECONDS)
                    http.deleteJson("/user", reauth, first.access)
                }
            assertThat(deletion.get(15, TimeUnit.SECONDS).status).isEqualTo(204)
            val result = login.get(15, TimeUnit.SECONDS)
            assertThat(result.status).isIn(200, 401)
            if (result.status == 200) {
                val candidate = open(result)
                if (candidate.userId == first.userId) {
                    assertThat(http.get("/user", candidate.access).status).isEqualTo(401)
                } else {
                    assertThat(http.get("/user", candidate.access).status).isEqualTo(200)
                    assertThat(http.get("/ddays", candidate.access).body).doesNotContain("old schedule")
                }
            }
        }
        assertThat(count("dday")).isZero()
        assertThat(http.get("/user", first.access).status).isEqualTo(401)
    }

    @Test
    fun `database device platform is an enum with only supported values`() {
        assertThat(
            jdbc.sql("SELECT enum_range(NULL::device_platform)::text").query(String::class.java).single(),
        ).isEqualTo("{WEB,IOS,ANDROID}")
        assertThat(
            jdbc
                .sql(
                    "SELECT udt_name FROM information_schema.columns WHERE table_schema = current_schema() AND table_name = 'device' AND column_name = 'platform'",
                ).query(String::class.java)
                .single(),
        ).isEqualTo("device_platform")
        assertThatThrownBy {
            jdbc.sql("SELECT CAST('DESKTOP' AS device_platform)").query(String::class.java).single()
        }.isInstanceOf(DataAccessException::class.java)
    }

    @Test
    fun `devices are shared by installation but account connections and sessions stay scoped to the user`() {
        val installation = UUID.randomUUID()
        val subject = UUID.randomUUID().toString()

        fun login(
            user: String,
            platform: String,
        ): Session =
            open(
                http.post(
                    "/auth/oauth/google",
                    oauthLoginJson(user).dropLast(1) + """, "device":{"installationId":"$installation","platform":"$platform"}}""",
                ),
            )
        val first = login(subject, "ANDROID")
        val second = login(subject, "ANDROID")
        login(subject, "IOS")
        login(subject, "WEB")
        val another = login(UUID.randomUUID().toString(), "ANDROID")
        assertThat(count("device")).isEqualTo(3)
        assertThat(count("account_device")).isEqualTo(4)
        assertThat(
            jdbc
                .sql(
                    "SELECT COUNT(*) FROM account_device GROUP BY device_id ORDER BY count(*) DESC LIMIT 1",
                ).query(Long::class.java)
                .single(),
        ).isEqualTo(2)
        assertThat(count("login_session")).isEqualTo(5)
        assertThat(count("login_log")).isEqualTo(5)
        assertThat(jdbc.sql("SELECT count(*) FROM login_session WHERE device_id IS NOT NULL").query(Long::class.java).single()).isEqualTo(5)
        val rotated = open(http.post("/auth/refresh", token(first.refresh)))
        assertThat(count("login_log")).isEqualTo(5)
        assertThat(http.post("/auth/logout", token(rotated.refresh)).status).isEqualTo(204)
        assertThat(http.get("/user", second.access).status).isEqualTo(200)
        assertThat(http.get("/user", another.access).status).isEqualTo(200)
        assertThat(count("account_device")).isEqualTo(4)
        assertThat(count("login_log")).isEqualTo(5)
    }

    @Test
    fun `successful token issuance updates only the session installation activity`() {
        val installation = UUID.randomUUID()
        val otherInstallation = UUID.randomUUID()
        val subject = UUID.randomUUID().toString()

        fun login(
            user: String,
            device: UUID,
        ): Session =
            open(
                http.post(
                    "/auth/oauth/google",
                    oauthLoginJson(user).dropLast(1) + """, "device":{"installationId":"$device","platform":"WEB"}}""",
                ),
            )

        fun activity(device: UUID): Pair<Instant, Instant> =
            jdbc
                .sql("SELECT last_login_at, last_token_issued_at FROM device WHERE installation_id = :id")
                .param("id", device)
                .query { rs, _ ->
                    rs.getObject("last_login_at", OffsetDateTime::class.java).toInstant() to
                        rs.getObject("last_token_issued_at", OffsetDateTime::class.java).toInstant()
                }.single()

        val first = login(subject, installation)
        login(UUID.randomUUID().toString(), installation)
        login(subject, otherInstallation)
        assertThat(activity(installation).first).isEqualTo(activity(installation).second)
        val loginAt = activity(installation).first
        val other = activity(otherInstallation)

        jdbc
            .sql("UPDATE device SET last_token_issued_at = TIMESTAMPTZ '2026-01-01 00:00:00Z' WHERE installation_id = :id")
            .param("id", installation)
            .update()
        val old = Instant.parse("2026-01-01T00:00:00Z")
        assertThat(http.get("/user", first.access).status).isEqualTo(200)
        assertThat(activity(installation).second).isEqualTo(old)
        assertThat(http.post("/auth/refresh", token("invalid-refresh")).status).isEqualTo(401)
        assertThat(activity(installation).second).isEqualTo(old)

        val rotated = open(http.post("/auth/refresh", token(first.refresh)))
        val refreshed = activity(installation)
        assertThat(refreshed.first).isEqualTo(loginAt)
        assertThat(refreshed.second).isAfter(old)
        assertThat(activity(otherInstallation)).isEqualTo(other)

        assertThat(http.post("/auth/refresh", token(first.refresh)).status).isEqualTo(401)
        assertThat(activity(installation)).isEqualTo(refreshed)
        assertThat(http.post("/auth/logout", token(rotated.refresh)).status).isEqualTo(204)
        assertThat(activity(installation)).isEqualTo(refreshed)
    }

    @Test
    fun `inactive device cleanup skips locked rows and preserves legacy inserts`() {
        val old = UUID.randomUUID()
        val legacy = UUID.randomUUID()
        jdbc
            .sql(
                """
                INSERT INTO device (id, installation_id, platform, created_at, last_login_at)
                VALUES (:id, :id, 'WEB', now(), now())
                """.trimIndent(),
            ).param("id", legacy)
            .update()
        assertThat(
            jdbc
                .sql("SELECT last_token_issued_at IS NOT NULL FROM device WHERE id=:id")
                .param("id", legacy)
                .query(Boolean::class.java)
                .single(),
        ).isTrue()
        jdbc
            .sql(
                """
                INSERT INTO device (id, installation_id, platform, created_at, last_login_at, last_token_issued_at)
                VALUES (:id, :id, 'WEB', now()-interval '100 days', now()-interval '100 days', now()-interval '100 days')
                """.trimIndent(),
            ).param("id", old)
            .update()
        dataSource.connection.use { connection ->
            connection.autoCommit = false
            connection.prepareStatement("SELECT id FROM device WHERE id=? FOR UPDATE").use { statement ->
                statement.setObject(1, old)
                statement.executeQuery().use { assertThat(it.next()).isTrue() }
            }
            assertThat(jdbc.sql("SELECT cleanup_inactive_devices()").query(Long::class.java).single()).isZero()
            assertThat(count("device")).isEqualTo(2)
            connection.commit()
        }
        assertThat(jdbc.sql("SELECT cleanup_inactive_devices()").query(Long::class.java).single()).isEqualTo(1)
        assertThat(jdbc.sql("SELECT id FROM device").query(UUID::class.java).single()).isEqualTo(legacy)
    }

    @Test
    fun `new device registration alerts at ten and above without blocking or re-alerting on reuse`() {
        val subject = UUID.randomUUID().toString()
        val first = UUID.randomUUID()

        fun login(
            installation: UUID,
            user: String = subject,
        ): HttpResult =
            http.post(
                "/auth/oauth/google",
                oauthLoginJson(user).dropLast(1) + """, "device":{"installationId":"$installation","platform":"WEB"}}""",
            )

        assertThat(login(first).status).isEqualTo(200)
        repeat(8) { assertThat(login(UUID.randomUUID()).status).isEqualTo(200) }
        assertThat(count("account_device")).isEqualTo(9)
        assertThat(login(first).status).isEqualTo(200)
        verify(alerts, never()).notify(ErrorAlertKind.DEVICE_REGISTRATION_THRESHOLD)

        // A tenth device in another account must not count toward this one.
        assertThat(login(first, UUID.randomUUID().toString()).status).isEqualTo(200)
        verify(alerts, never()).notify(ErrorAlertKind.DEVICE_REGISTRATION_THRESHOLD)

        // If the tenth association rolls back, the warning must not be emitted.
        jdbc.sql("ALTER TABLE login_log ADD CONSTRAINT test_reject_tenth CHECK (false) NOT VALID").update()
        try {
            assertThat(login(UUID.randomUUID()).status).isEqualTo(500)
            verify(alerts, never()).notify(ErrorAlertKind.DEVICE_REGISTRATION_THRESHOLD)
            assertThat(count("account_device")).isEqualTo(10)
        } finally {
            jdbc.sql("ALTER TABLE login_log DROP CONSTRAINT test_reject_tenth").update()
        }

        val pool = Executors.newFixedThreadPool(2)
        val gate = CyclicBarrier(2)
        try {
            val results =
                List(2) {
                    pool.submit<HttpResult> {
                        gate.await(5, TimeUnit.SECONDS)
                        login(UUID.randomUUID())
                    }
                }
            results.forEach { assertThat(it.get(15, TimeUnit.SECONDS).status).isEqualTo(200) }
        } finally {
            pool.shutdownNow()
        }
        // Distinct tenth and eleventh devices register even when requests overlap.
        assertThat(count("account_device")).isEqualTo(12)
        verify(alerts, times(2)).notify(ErrorAlertKind.DEVICE_REGISTRATION_THRESHOLD)
        assertThat(login(first).status).isEqualTo(200)
        assertThat(count("account_device")).isEqualTo(12)
        verify(alerts, times(2)).notify(ErrorAlertKind.DEVICE_REGISTRATION_THRESHOLD)
    }

    @Test
    fun `login history insertion failure rolls back registration and session`() {
        // This disposable test schema rejects the history write in the successful login transaction.
        jdbc.sql("ALTER TABLE login_log ADD CONSTRAINT test_reject_history CHECK (false)").update()
        try {
            val install = UUID.randomUUID()
            val subject = UUID.randomUUID().toString()
            val failed =
                http.post(
                    "/auth/oauth/google",
                    oauthLoginJson(subject).dropLast(1) + """, "device":{"installationId":"$install","platform":"WEB"}}""",
                )
            assertThat(failed.status).isEqualTo(500)
            listOf("app_user", "social_account", "device", "account_device", "login_session", "login_log", "refresh_token").forEach {
                assertThat(count(it)).describedAs(it).isZero()
            }
        } finally {
            jdbc.sql("ALTER TABLE login_log DROP CONSTRAINT test_reject_history").update()
        }
    }

    @Test
    fun `legacy and invalid requests do not fabricate device identities`() {
        session()
        assertThat(count("device")).isZero()
        assertThat(count("account_device")).isZero()
        assertThat(count("login_session")).isEqualTo(1)
        assertThat(count("login_log")).isEqualTo(1)
        val install = UUID.randomUUID()
        assertThat(
            http.post("/auth/oauth/google", """{"token":"invalid","device":{"installationId":"$install","platform":"IOS"}}""").status,
        ).isEqualTo(401)
        assertThat(
            http.post("/auth/oauth/google", """{"token":"valid","device":{"installationId":"not-a-uuid","platform":"IOS"}}""").status,
        ).isEqualTo(400)
        assertThat(
            http.post("/auth/oauth/google", """{"token":"valid","device":{"installationId":"$install","platform":"DESKTOP"}}""").status,
        ).isEqualTo(400)
        assertThat(count("device")).isZero()
        assertThat(count("account_device")).isZero()
        assertThat(count("login_log")).isEqualTo(1)
    }

    @Test
    fun `the same provider account returns the existing user`() {
        val subject = "google-${UUID.randomUUID()}"
        val created = session("google", subject, "first@example.com", "Old")
        val again = session("google", subject, "Second@Example.com", "New")

        assertThat(again.userId).isEqualTo(created.userId)
        assertThat(again.refresh).isNotEqualTo(created.refresh)
        assertThat(again.email).isEqualTo("second@example.com")
        assertThat(again.nickname).isEqualTo("New")
        assertThat(count("app_user")).isEqualTo(1)
        assertThat(count("social_account")).isEqualTo(1)
        assertThat(count("refresh_token")).isEqualTo(2)

        val otherProvider = session("kakao", subject, "second@example.com", "Kakao")
        assertThat(otherProvider.userId).isNotEqualTo(created.userId)
        assertThat(count("app_user")).isEqualTo(2)
    }

    @Test
    fun `apple name is stored only on the first login`() {
        val subject = "apple-${UUID.randomUUID()}"
        val created =
            http.post(
                "/auth/oauth/APPLE",
                oauthLoginJson(subject, email = null, name = "홍길동"),
            )
        assertThat(created.status).isEqualTo(200)
        val first = mapper.readTree(created.body)
        assertThat(first.path("user").path("nickname").asString()).isEqualTo("홍길동")
        assertThat(first.path("user").path("email").isNull).isTrue()

        val again =
            http.post(
                "/auth/oauth/apple",
                oauthLoginJson(subject, email = "Ada@Apple.com", name = "Someone Else"),
            )
        assertThat(again.status).isEqualTo(200)
        val second = mapper.readTree(again.body)
        assertThat(second.path("user").path("id").asString()).isEqualTo(first.path("user").path("id").asString())
        assertThat(second.path("user").path("nickname").asString()).isEqualTo("홍길동")
        assertThat(second.path("user").path("email").asString()).isEqualTo("ada@apple.com")
        assertThat(count("app_user")).isEqualTo(1)
    }

    @Test
    fun `an invalid provider token is rejected`() {
        val invalid = http.post("/auth/oauth/google", """{"token":"invalid"}""")
        val unavailable = http.post("/auth/oauth/naver", """{"token":"unavailable"}""")
        val missing = http.post("/auth/oauth/kakao", "{}")
        val blank = http.post("/auth/oauth/kakao", """{"token":"  "}""")
        val badEmail = http.post("/auth/oauth/google", oauthLoginJson("user-1", "not-an-email", "Nick"))

        assertThat(invalid.status).isEqualTo(401)
        assertThat(mapper.readTree(invalid.body).path("error").asString()).isEqualTo("OAuth token is invalid")
        assertThat(unavailable.status).isEqualTo(503)
        assertThat(unavailable.body).contains("Naver sign-in is unavailable")
        assertThat(missing.status).isEqualTo(400)
        assertThat(missing.body).contains("token is required")
        assertThat(blank.status).isEqualTo(400)
        assertThat(badEmail.status).isEqualTo(200)
        assertThat(
            mapper
                .readTree(badEmail.body)
                .path("user")
                .path("email")
                .isNull,
        ).isTrue()
        assertThat(
            mapper
                .readTree(badEmail.body)
                .path("user")
                .path("nickname")
                .asString(),
        ).isEqualTo("Nick")
        assertThat(count("app_user")).isEqualTo(1)
    }

    @Test
    fun `an unsupported provider is rejected`() {
        val facebook = http.post("/auth/oauth/facebook", oauthLoginJson("user-1", "a@example.com"))
        val blankProvider = http.post("/auth/oauth/password", oauthLoginJson("user-1"))
        assertThat(facebook.status).isEqualTo(400)
        assertThat(mapper.readTree(facebook.body).path("error").asString()).isEqualTo("Unsupported OAuth provider")
        assertThat(blankProvider.status).isEqualTo(400)
        assertThat(blankProvider.body).isEqualTo(facebook.body)
        assertThat(count("app_user")).isZero()
    }

    @Test
    fun `password signup and login are not available`() {
        val body = """{"email":"person@example.com","password":"correct-horse"}"""
        assertThat(http.post("/auth/signup", body).status).isEqualTo(404)
        assertThat(http.post("/auth/login", body).status).isEqualTo(404)

        val userId = UUID.fromString(session().userId)
        assertThatThrownBy {
            jdbc
                .sql(
                    """
                    INSERT INTO social_account (id, user_id, provider, provider_user_id, created_at, updated_at)
                    VALUES (:id, :userId, 'password', 'x', 0, 0)
                    """.trimIndent(),
                ).param("id", UUID.randomUUID())
                .param("userId", userId)
                .update()
        }.isInstanceOf(DataAccessException::class.java)
    }

    @Test
    fun `a long provider nickname is stored within the column`() {
        val nickname = "n".repeat(150)
        val created = http.post("/auth/oauth/kakao", oauthLoginJson("kakao-user", "a@example.com", nickname))
        assertThat(created.status).isEqualTo(200)
        assertThat(
            mapper
                .readTree(created.body)
                .path("user")
                .path("nickname")
                .asString(),
        ).hasSize(100)
    }

    @Test
    fun `refresh rotates and reuse revokes only that family`() {
        val subject = "user-${UUID.randomUUID()}"
        val first = session("google", subject)
        val second = session("google", subject)

        val rotated = open(http.post("/auth/refresh", token(first.refresh)))
        assertThat(rotated.refresh).isNotEqualTo(first.refresh)
        assertThat(rotated.access).isNotEqualTo(first.access)
        assertThat(http.get("/user", rotated.access).status).isEqualTo(200)

        val next = open(http.post("/auth/refresh", token(rotated.refresh)))
        val reused = http.post("/auth/refresh", token(first.refresh))
        assertThat(reused.status).isEqualTo(401)
        assertThat(reused.body).contains("Refresh token is invalid")
        assertThat(http.post("/auth/refresh", token(next.refresh)).status).isEqualTo(401)
        assertThat(http.get("/user", next.access).status).isEqualTo(401)

        val otherFamily = open(http.post("/auth/refresh", token(second.refresh)))
        assertThat(http.get("/user", otherFamily.access).status).isEqualTo(200)
        assertThat(countWhere("revoked_at IS NOT NULL")).isEqualTo(count("refresh_token") - 1)
    }

    @Test
    fun `concurrent first logins return one success and one conflict without orphan accounts`() {
        val subject = "first-login-race-${UUID.randomUUID()}"
        val gate = 49382712L
        jdbc
            .sql(
                """
                CREATE FUNCTION pause_social_insert() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN PERFORM pg_advisory_xact_lock($gate); RETURN NEW; END
                $$
                """.trimIndent(),
            ).update()
        jdbc
            .sql(
                "CREATE TRIGGER pause_social_insert BEFORE INSERT ON social_account FOR EACH ROW EXECUTE FUNCTION pause_social_insert()",
            ).update()
        val pool = Executors.newFixedThreadPool(2)
        try {
            dataSource.connection.use { connection ->
                connection.createStatement().use { statement ->
                    statement.execute("SELECT pg_advisory_lock($gate)")
                    try {
                        val requests =
                            List(2) {
                                pool.submit<HttpResult> { http.post("/auth/oauth/google", oauthLoginJson(subject)) }
                            }
                        awaitLock("locktype = 'advisory' AND objid = $gate", minimumWaiters = 2)
                        statement.execute("SELECT pg_advisory_unlock($gate)")
                        val results = requests.map { it.get(10, TimeUnit.SECONDS) }
                        assertThat(results.map { it.status }).containsExactlyInAnyOrder(200, 409)
                        val conflict = mapper.readTree(results.single { it.status == 409 }.body)
                        assertThat(conflict.path("code").asString()).isEqualTo("ACCOUNT_ALREADY_REGISTERED")
                        assertThat(conflict.path("message").asString()).isEqualTo(conflict.path("error").asString())
                        assertThat(conflict.path("error").asString())
                            .isEqualTo("동일 계정의 가입이 이미 완료되었습니다. 다시 로그인해 주세요.")
                        val winner = open(results.single { it.status == 200 })
                        assertThat(count("app_user")).isEqualTo(1)
                        assertThat(count("social_account")).isEqualTo(1)
                        assertThat(count("refresh_token")).isEqualTo(1)
                        assertThat(http.get("/user", winner.access).status).isEqualTo(200)
                        val later = session("google", subject)
                        assertThat(later.userId).isEqualTo(winner.userId)
                        assertThat(count("app_user")).isEqualTo(1)
                        assertThat(count("refresh_token")).isEqualTo(2)
                    } finally {
                        statement.execute("SELECT pg_advisory_unlock($gate)")
                    }
                }
            }
        } finally {
            pool.shutdownNow()
            jdbc.sql("DROP TRIGGER pause_social_insert ON social_account").update()
            jdbc.sql("DROP FUNCTION pause_social_insert()").update()
        }
    }

    @Test
    fun `session issuance failure rolls back the new account and user`() {
        jdbc
            .sql(
                """
                CREATE FUNCTION fail_session_insert() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN RAISE EXCEPTION 'synthetic session insert failure' USING ERRCODE = '23514'; END
                $$
                """.trimIndent(),
            ).update()
        jdbc
            .sql(
                "CREATE TRIGGER fail_session_insert BEFORE INSERT ON refresh_token FOR EACH ROW EXECUTE FUNCTION fail_session_insert()",
            ).update()
        val subject = "failed-registration-${UUID.randomUUID()}"
        try {
            assertThat(http.post("/auth/oauth/google", oauthLoginJson(subject)).status).isEqualTo(500)
            assertThat(count("app_user")).isZero()
            assertThat(count("social_account")).isZero()
            assertThat(count("refresh_token")).isZero()
        } finally {
            jdbc.sql("DROP TRIGGER fail_session_insert ON refresh_token").update()
            jdbc.sql("DROP FUNCTION fail_session_insert()").update()
        }
        assertThat(http.post("/auth/oauth/google", oauthLoginJson(subject)).status).isEqualTo(200)
        assertThat(count("app_user")).isEqualTo(1)
    }

    @Test
    fun `concurrent refreshes issue one replacement and commit family revocation`() {
        val first = session("google", "race-${UUID.randomUUID()}")
        val start = CyclicBarrier(2)
        Executors.newFixedThreadPool(2).use { pool ->
            val calls =
                List(2) {
                    pool.submit<HttpResult> {
                        start.await(5, TimeUnit.SECONDS)
                        http.post("/auth/refresh", token(first.refresh))
                    }
                }
            val results = calls.map { it.get(15, TimeUnit.SECONDS) }
            assertThat(results.map { it.status }).containsExactlyInAnyOrder(200, 401)
            assertThat(count("refresh_token")).isEqualTo(2)
            assertThat(countWhere("revoked_at IS NOT NULL")).isEqualTo(2)
            val winner = open(results.single { it.status == 200 })
            assertThat(http.post("/auth/refresh", token(winner.refresh)).status).isEqualTo(401)
        }
    }

    @Test
    fun `ancestor replay cannot leave a concurrently issued descendant active`() {
        val subject = "user-${UUID.randomUUID()}"
        val first = session("google", subject)
        val independent = session("google", subject)
        val successor = open(http.post("/auth/refresh", token(first.refresh)))
        // Pause the next INSERT after the active token has been claimed. This makes the
        // rotation/replay interleaving reproducible against real PostgreSQL via HTTP.
        val gate = 49382711L
        jdbc
            .sql(
                """
                CREATE FUNCTION pause_refresh_insert() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN PERFORM pg_advisory_xact_lock($gate); RETURN NEW; END
                $$
                """.trimIndent(),
            ).update()
        jdbc
            .sql(
                "CREATE TRIGGER pause_refresh_insert BEFORE INSERT ON refresh_token FOR EACH ROW EXECUTE FUNCTION pause_refresh_insert()",
            ).update()
        val pool = Executors.newFixedThreadPool(2)
        try {
            dataSource.connection.use { connection ->
                connection.createStatement().use { statement ->
                    statement.execute("SELECT pg_advisory_lock($gate)")
                    try {
                        val rotating = pool.submit<HttpResult> { http.post("/auth/refresh", token(successor.refresh)) }
                        awaitLock("locktype = 'advisory' AND objid = $gate")
                        val replay = pool.submit<HttpResult> { http.post("/auth/refresh", token(first.refresh)) }
                        awaitLock("locktype = 'transactionid'")
                        statement.execute("SELECT pg_advisory_unlock($gate)")
                        val descendant = open(rotating.get(10, TimeUnit.SECONDS))
                        assertThat(replay.get(10, TimeUnit.SECONDS).status).isEqualTo(401)
                        assertThat(http.post("/auth/refresh", token(descendant.refresh)).status).isEqualTo(401)
                        assertThat(http.post("/auth/refresh", token(independent.refresh)).status).isEqualTo(200)
                    } finally {
                        statement.execute("SELECT pg_advisory_unlock($gate)")
                    }
                }
            }
        } finally {
            pool.shutdownNow()
            jdbc.sql("DROP TRIGGER pause_refresh_insert ON refresh_token").update()
            jdbc.sql("DROP FUNCTION pause_refresh_insert()").update()
        }
    }

    private fun awaitLock(
        condition: String,
        minimumWaiters: Int = 1,
    ) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            if (jdbc
                    .sql(
                        "SELECT COUNT(*) FROM pg_locks WHERE NOT granted AND $condition",
                    ).query(Long::class.java)
                    .single() >= minimumWaiters
            ) {
                return
            }
            Thread.sleep(10)
        }
        error("Concurrent request did not reach the expected database lock")
    }

    @Test
    fun `logout revokes only the session even when a rotated predecessor is presented`() {
        val subject = "user-${UUID.randomUUID()}"
        val first = session("naver", subject)
        val second = session("naver", subject)

        val successor = open(http.post("/auth/refresh", token(first.refresh)))
        val loggedOut = http.post("/auth/logout", token(first.refresh))
        assertThat(loggedOut.status).isEqualTo(204)
        assertThat(loggedOut.body).isEmpty()
        assertThat(http.post("/auth/refresh", token(first.refresh)).status).isEqualTo(401)
        assertThat(http.get("/user", first.access).status).isEqualTo(401)
        assertThat(http.get("/user", successor.access).status).isEqualTo(401)
        assertThat(http.post("/auth/refresh", token(successor.refresh)).status).isEqualTo(401)
        assertThat(http.post("/auth/logout", token(first.refresh)).status).isEqualTo(204)
        assertThat(http.post("/auth/logout", """{"refreshToken":"not-a-stored-token"}""").status).isEqualTo(204)

        val stillThere = open(http.post("/auth/refresh", token(second.refresh)))
        assertThat(http.get("/user", stillThere.access).status).isEqualTo(200)
        assertThat(http.post("/auth/logout", """{"refreshToken":""}""").status).isEqualTo(400)
    }

    @Test
    fun `a signed token must match an active session owned by its subject`() {
        val first = session()
        val second = session()
        val secondSession =
            jdbc
                .sql("SELECT family_id FROM refresh_token WHERE user_id = :id")
                .param("id", UUID.fromString(second.userId))
                .query(UUID::class.java)
                .single()
        val userId = UUID.fromString(first.userId)
        assertThat(http.get("/user", accessTokens.issue(userId, UUID.randomUUID())).status).isEqualTo(401)
        assertThat(http.get("/user", accessTokens.issue(userId, secondSession)).status).isEqualTo(401)
        assertThat(http.get("/user", first.access).status).isEqualTo(200)
    }

    @Test
    fun `expired login session rejects an otherwise valid access token`() {
        val first = session()
        jdbc
            .sql("UPDATE refresh_token SET expires_at = :expired WHERE user_id = :id")
            .param("expired", OffsetDateTime.now().minusMinutes(1))
            .param("id", UUID.fromString(first.userId))
            .update()
        assertThat(http.get("/user", first.access).status).isEqualTo(401)
        assertThat(http.post("/auth/refresh", token(first.refresh)).status).isEqualTo(401)
    }

    @Test
    fun `rotation racing logout cannot leave a descendant usable`() {
        val subject = "logout-race-${UUID.randomUUID()}"
        val first = session(subject = subject)
        val other = session(subject = subject)
        val start = CyclicBarrier(2)
        Executors.newFixedThreadPool(2).use { pool ->
            val rotating =
                pool.submit<HttpResult> {
                    start.await(5, TimeUnit.SECONDS)
                    http.post("/auth/refresh", token(first.refresh))
                }
            val logout =
                pool.submit<HttpResult> {
                    start.await(5, TimeUnit.SECONDS)
                    http.post("/auth/logout", token(first.refresh))
                }
            assertThat(logout.get(15, TimeUnit.SECONDS).status).isEqualTo(204)
            val result = rotating.get(15, TimeUnit.SECONDS)
            assertThat(result.status).isIn(200, 401)
            if (result.status == 200) {
                val successor = open(result)
                assertThat(http.get("/user", successor.access).status).isEqualTo(401)
                assertThat(http.post("/auth/refresh", token(successor.refresh)).status).isEqualTo(401)
            }
            assertThat(http.get("/user", first.access).status).isEqualTo(401)
            assertThat(http.post("/auth/refresh", token(first.refresh)).status).isEqualTo(401)
            assertThat(http.get("/user", other.access).status).isEqualTo(200)
        }
    }

    @Test
    fun `protected endpoint requires a user access token`() {
        val missing = http.get("/user")
        assertThat(missing.status).isEqualTo(401)
        assertThat(mapper.readTree(missing.body).path("error").asString()).isEqualTo("Authentication is required")
        assertThat(missing.setCookie).isNull()

        val garbage = http.get("/user", "not-a-jwt")
        assertThat(garbage.status).isEqualTo(401)
        assertThat(garbage.body).contains("Authentication is required")

        val created = session()
        val parts = created.access.split('.')
        val tampered = parts[2].replaceFirstChar { if (it == 'A') 'B' else 'A' }
        assertThat(http.get("/user", "${parts[0]}.${parts[1]}.$tampered").status).isEqualTo(401)

        val asAdmin = http.get("/user", "test-admin-token")
        assertThat(asAdmin.status).isEqualTo(401)
        assertThat(asAdmin.body).contains("Authentication is required")

        val adminWithUser = http.post("/admin/holidays/sync", token = created.access)
        assertThat(adminWithUser.status).isEqualTo(401)
        assertThat(mapper.readTree(adminWithUser.body).path("code").asString()).isEqualTo("AUTHENTICATION_REQUIRED")
        assertThat(mapper.readTree(adminWithUser.body).path("message").asString()).isEqualTo("Admin token is missing or invalid")

        val admin = http.post("/admin/holidays/sync", token = "test-admin-token")
        assertThat(admin.status).isEqualTo(503)
    }

    @Test
    fun `public routes stay public and api docs stay off`() {
        assertThat(http.get("/ping").status).isEqualTo(200)
        assertThat(http.get("/actuator/health").status).isEqualTo(200)
        assertThat(http.get("/holidays?year=2026").status).isEqualTo(200)
        assertThat(http.post("/holidays/sync?year=2026").status).isEqualTo(404)
        assertThat(http.get("/v3/api-docs").status).isEqualTo(404)
        assertThat(http.get("/v3/api-docs.yaml").status).isEqualTo(404)
        assertThat(http.get("/docs").status).isEqualTo(404)
        assertThat(http.get("/docs/scalar.js").status).isEqualTo(404)
        assertThat(http.get("/swagger-ui.html").status).isEqualTo(404)
        assertThat(http.get("/swagger-ui/index.html").status).isEqualTo(404)
    }

    @Test
    fun `cleanup removes expired ancestors without affecting a live successor`() {
        val subject = "cleanup-${UUID.randomUUID()}"
        val first = session(subject = subject)
        val sibling = session(subject = subject)
        val rotated = open(http.post("/auth/refresh", token(first.refresh)))
        jdbc
            .sql("UPDATE refresh_token SET expires_at = :expired WHERE token_hash = :hash")
            .param("expired", OffsetDateTime.now().minusMinutes(1))
            .param("hash", TokenHasher.sha256(first.refresh))
            .update()

        // Replaying an expired token is rejected even before the cron job runs.
        assertThat(http.post("/auth/refresh", token(first.refresh)).status).isEqualTo(401)
        assertThat(http.get("/user", rotated.access).status).isEqualTo(200)
        assertThat(cleanup()).isEqualTo(1)
        assertThat(count("refresh_token")).isEqualTo(2)
        assertThat(http.post("/auth/refresh", token(first.refresh)).status).isEqualTo(401)
        assertThat(http.get("/user", rotated.access).status).isEqualTo(200)
        assertThat(http.get("/user", sibling.access).status).isEqualTo(200)
    }

    @Test
    fun `expiration rejects a token even before scheduled deletion`() {
        val expired = session()
        jdbc
            .sql("UPDATE refresh_token SET expires_at = :expired WHERE token_hash = :hash")
            .param("expired", OffsetDateTime.now().minusMinutes(1))
            .param("hash", TokenHasher.sha256(expired.refresh))
            .update()
        val result = http.post("/auth/refresh", token(expired.refresh))
        assertThat(result.status).isEqualTo(401)
        assertThat(mapper.readTree(result.body).path("code").asString()).isEqualTo("INVALID_REFRESH_TOKEN")
        assertThat(count("refresh_token")).isEqualTo(1)
        assertThat(cleanup()).isEqualTo(1)
        assertThat(http.post("/auth/refresh", token(expired.refresh)).status).isEqualTo(401)
    }

    @Test
    fun `cleanup skips expired rows locked by an in-flight transaction`() {
        val expired = session()
        jdbc
            .sql("UPDATE refresh_token SET expires_at = :expired WHERE token_hash = :hash")
            .param("expired", OffsetDateTime.now().minusMinutes(1))
            .param("hash", TokenHasher.sha256(expired.refresh))
            .update()

        dataSource.connection.use { connection ->
            connection.autoCommit = false
            connection.prepareStatement("SELECT id FROM refresh_token WHERE token_hash = ? FOR UPDATE").use { statement ->
                statement.setString(1, TokenHasher.sha256(expired.refresh))
                statement.executeQuery().use { assertThat(it.next()).isTrue() }
            }
            assertThat(cleanup()).isZero()
            assertThat(count("refresh_token")).isEqualTo(1)
            connection.commit()
        }
        assertThat(cleanup()).isEqualTo(1)
    }

    private fun cleanup(): Long = jdbc.sql("SELECT cleanup_expired_refresh_tokens()").query(Long::class.java).single()

    private fun token(refresh: String): String = """{"refreshToken":"$refresh"}"""

    private fun session(
        provider: String = "google",
        subject: String = UUID.randomUUID().toString(),
        email: String? = "$subject@example.com",
        nickname: String? = null,
    ): Session = open(http.post("/auth/oauth/$provider", oauthLoginJson(subject, email, nickname)))

    private fun open(result: HttpResult): Session {
        assertThat(result.status).isEqualTo(200)
        return Session(mapper.readTree(result.body))
    }

    private fun count(table: String): Long = jdbc.sql("SELECT COUNT(*) FROM $table").query(Long::class.java).single()

    private fun countWhere(where: String): Long =
        jdbc.sql("SELECT COUNT(*) FROM refresh_token WHERE $where").query(Long::class.java).single()

    private fun userColumns(): List<String> =
        jdbc
            .sql(
                """
                SELECT column_name
                FROM information_schema.columns
                WHERE table_schema = current_schema() AND LOWER(table_name) = 'app_user'
                """.trimIndent(),
            ).query(String::class.java)
            .list()
            .map { column -> column?.lowercase() ?: "" }

    private class Session(
        node: JsonNode,
    ) {
        val access: String = node.path("accessToken").asString()
        val refresh: String = node.path("refreshToken").asString()
        val userId: String = node.path("user").path("id").asString()
        val email: String = node.path("user").path("email").asString()
        val nickname: String = node.path("user").path("nickname").asString()
    }
}

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["tring.auth.oauth.google-client-ids="],
)
class OAuthUnconfiguredProviderTest {
    @field:LocalServerPort
    var port: Int = 0

    @MockitoBean
    lateinit var alerts: DiscordErrorAlerts

    private val http: AuthHttp by lazy { AuthHttp(port) }

    @Test
    fun `a provider without client ids is unavailable`() {
        val google = http.post("/auth/oauth/google", oauthLoginJson("google-user", "a@example.com"))
        assertThat(google.status).isEqualTo(503)
        assertThat(
            JsonMapper
                .builder()
                .build()
                .readTree(google.body)
                .path("error")
                .asString(),
        ).isEqualTo("Google sign-in is not configured")

        val naver = http.post("/auth/oauth/naver", oauthLoginJson("naver-user", "a@example.com"))
        assertThat(naver.status).isEqualTo(200)
    }
}
