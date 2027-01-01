package club.getagrip.tring.notification
import club.getagrip.tring.auth.AuthHttp
import club.getagrip.tring.auth.oauthLoginJson
import club.getagrip.tring.time.StorageClock
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.doReturn
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.transaction.support.TransactionSynchronizationManager
import tools.jackson.databind.json.JsonMapper
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PushEndpointTest(
    @Autowired private val delivery: PushDelivery,
    @Autowired private val jdbc: JdbcClient,
) {
    @MockitoSpyBean lateinit var clock: StorageClock

    @field:LocalServerPort var port: Int = 0
    private val http by lazy { AuthHttp(port) }
    private val mapper = JsonMapper.builder().build()

    @BeforeEach fun clear() {
        jdbc.sql("DELETE FROM app_user").update()
    }

    @Test
    fun `scheduler calls fake transport outside DB transaction and never repeats a successful occurrence`() {
        val today = java.time.LocalDate.now(pushZone)
        val midnight = today.atStartOfDay(pushZone).toInstant()
        doReturn(midnight.minusSeconds(5)).`when`(clock).instant()
        val (access, _) = login(UUID.randomUUID(), UUID.randomUUID())
        val path = "/devices/push-subscription"
        assertThat(http.put(path, """{"kind":"FID","target":"synthetic-${UUID.randomUUID()}"}""", access).status).isEqualTo(204)
        val created = http.post("/ddays", """{"name":"sensitive example","date":"$today","notificationEnabled":true}""", access)
        assertThat(created.status).isEqualTo(201)
        var sent = 0
        val provider =
            object : PushTransport {
                override fun send(
                    claim: PushClaim,
                    now: java.time.Instant,
                ): SendOutcome {
                    assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse()
                    assertThat(claim.kind).isEqualTo(PushTargetKind.FID)
                    sent += 1
                    return SendOutcome.SENT
                }
            }
        val scheduler = PushScheduler(delivery, provider, clock)
        doReturn(midnight.plusSeconds(1)).`when`(clock).instant()
        scheduler.tick()
        assertThat(sent).isEqualTo(1)
        doReturn(midnight.plusSeconds(10)).`when`(clock).instant()
        scheduler.tick()
        assertThat(sent).isEqualTo(1)
        assertThat(jdbc.sql("SELECT count(*) FROM dday_push_job").query(Long::class.java).single()).isZero()
    }

    @Test
    fun `scheduler rechecks deadline after slow provider authorization`() {
        val today = java.time.LocalDate.now(pushZone)
        val midnight = today.atStartOfDay(pushZone).toInstant()
        doReturn(midnight.minusSeconds(5)).`when`(clock).instant()
        val (access, _) = login(UUID.randomUUID(), UUID.randomUUID())
        assertThat(
            http.put("/devices/push-subscription", """{"kind":"FID","target":"synthetic-${UUID.randomUUID()}"}""", access).status,
        ).isEqualTo(204)
        assertThat(http.post("/ddays", """{"name":"private","date":"$today","notificationEnabled":true}""", access).status).isEqualTo(201)
        var prepared = false
        var sent = false
        val provider =
            object : PushTransport {
                override fun prepare(): Boolean {
                    assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse()
                    prepared = true
                    doReturn(midnight.plusSeconds(901)).`when`(clock).instant()
                    return true
                }

                override fun send(
                    claim: PushClaim,
                    now: java.time.Instant,
                ): SendOutcome {
                    sent = true
                    return SendOutcome.SENT
                }
            }
        doReturn(midnight.plusSeconds(899)).`when`(clock).instant()
        PushScheduler(delivery, provider, clock).tick()
        assertThat(prepared).isTrue()
        assertThat(sent).isFalse()
        assertThat(jdbc.sql("SELECT count(*) FROM dday_push_delivery").query(Long::class.java).single()).isZero()
        assertThat(jdbc.sql("SELECT count(*) FROM dday_push_job").query(Long::class.java).single()).isZero()
    }

    @Test
    fun `authorization failure does not consume an eligible reservation`() {
        val today = java.time.LocalDate.now(pushZone)
        val midnight = today.atStartOfDay(pushZone).toInstant()
        doReturn(midnight.minusSeconds(5)).`when`(clock).instant()
        val (access, _) = login(UUID.randomUUID(), UUID.randomUUID())
        assertThat(
            http.put("/devices/push-subscription", """{"kind":"FID","target":"synthetic-${UUID.randomUUID()}"}""", access).status,
        ).isEqualTo(204)
        assertThat(http.post("/ddays", """{"name":"private","date":"$today","notificationEnabled":true}""", access).status).isEqualTo(201)
        val provider =
            object : PushTransport {
                override fun prepare(): Boolean = false

                override fun send(
                    claim: PushClaim,
                    now: java.time.Instant,
                ): SendOutcome = error("Send must not occur when authorization fails")
            }
        doReturn(midnight.plusSeconds(1)).`when`(clock).instant()
        PushScheduler(delivery, provider, clock).tick()
        assertThat(jdbc.sql("SELECT count(*) FROM dday_push_delivery").query(Long::class.java).single()).isZero()
        assertThat(jdbc.sql("SELECT count(*) FROM dday_push_job").query(Long::class.java).single()).isEqualTo(1)
    }

    @Test
    fun `legacy preference stays off and omitted updates preserve explicit settings`() {
        val access = login(UUID.randomUUID(), UUID.randomUUID()).first
        val created = http.post("/ddays", """{"name":"test","date":"2027-01-02"}""", access)
        assertThat(created.status).isEqualTo(201)
        val item = mapper.readTree(created.body)
        val id = item.path("id").asString()
        assertThat(item.path("notificationEnabled").asBoolean()).isFalse()
        val edit = """{"name":"test","date":"2027-01-02","notificationEnabled":true,"targetTime":"08:30"}"""
        assertThat(http.put("/ddays/$id", edit, access).status).isEqualTo(200)
        val omitted = http.put("/ddays/$id", """{"name":"updated","date":"2027-01-03"}""", access)
        val after = mapper.readTree(omitted.body)
        assertThat(after.path("notificationEnabled").asBoolean()).isTrue()
        assertThat(after.path("targetTime").asString()).startsWith("08:30")
        val reset =
            http.put(
                "/ddays/$id",
                """{"name":"updated","date":"2027-01-03","targetTime":null,"notificationEnabled":false}""",
                access,
            )
        val final = mapper.readTree(reset.body)
        assertThat(final.path("notificationEnabled").asBoolean()).isFalse()
        assertThat(final.path("targetTime").isNull).isTrue()
    }

    @Test
    fun `registration binds latest session and claims once across account changes`() {
        val today = java.time.LocalDate.now(pushZone)
        val fixed = today.atStartOfDay(pushZone).toInstant().plusSeconds(10)
        doReturn(fixed.minusSeconds(20)).`when`(clock).instant()
        val device = UUID.randomUUID()
        val (first, _) = login(UUID.randomUUID(), device)
        val firstOwner = owner(first)
        val path = "/devices/push-subscription"
        val target = """{"target":"synthetic-${UUID.randomUUID()}","kind":"FID"}"""
        assertThat(http.put(path, target).status).isEqualTo(401)
        assertThat(http.put(path, target, first).status).isEqualTo(204)
        val created = http.post("/ddays", """{"name":"private schedule","date":"$today","notificationEnabled":true}""", first)
        assertThat(created.status).isEqualTo(201)
        val id = UUID.fromString(mapper.readTree(created.body).path("id").asString())
        assertThat(delivery.claim(firstOwner, id)).isEmpty()
        doReturn(fixed).`when`(clock).instant()
        val gate = CountDownLatch(1)
        val workers =
            List(2) {
                CompletableFuture.supplyAsync {
                    gate.await(5, TimeUnit.SECONDS)
                    delivery.claim(firstOwner, id)
                }
            }
        gate.countDown()
        val claims = workers.flatMap { it.get(10, TimeUnit.SECONDS) }
        assertThat(claims).hasSize(1)
        assertThat(delivery.claim(firstOwner, id)).isEmpty()
        assertThat(delivery.stillCurrent(claims.single())).isTrue()
        doReturn(fixed.plusSeconds(1)).`when`(clock).instant()
        val (second, _) = login(UUID.randomUUID(), device)
        assertThat(delivery.stillCurrent(claims.single())).isFalse()
        assertThat(http.put(path, target, first).status).isEqualTo(409)
        assertThat(http.put(path, target, second).status).isEqualTo(204)
        assertThat(http.delete(path, first).status).isEqualTo(204)
        assertThat(
            jdbc
                .sql(
                    "SELECT count(*) FROM device_push_subscription WHERE user_id=:owner",
                ).param("owner", owner(second))
                .query(Long::class.java)
                .single(),
        ).isEqualTo(1)
        assertThat(http.delete(path, second).status).isEqualTo(204)
    }

    @Test
    fun `completed occurrence advances recurrence and disabling cancels queue before sending`() {
        val today = java.time.LocalDate.now(pushZone)
        val midnight = today.atStartOfDay(pushZone).toInstant()
        doReturn(midnight.minusSeconds(5)).`when`(clock).instant()
        val (access, _) = login(UUID.randomUUID(), UUID.randomUUID())
        val owner = owner(access)
        assertThat(
            http.put("/devices/push-subscription", """{"kind":"TOKEN","target":"fake-${UUID.randomUUID()}"}""", access).status,
        ).isEqualTo(204)
        val recurring =
            """{"name":"private","date":"$today","notificationEnabled":true,""" +
                """"recurrence":{"frequency":"WEEKLY","weekdays":["${today.dayOfWeek}"]}}"""
        val created = http.post("/ddays", recurring, access)
        assertThat(created.status).isEqualTo(201)
        val id = UUID.fromString(mapper.readTree(created.body).path("id").asString())
        doReturn(midnight.plusSeconds(1)).`when`(clock).instant()
        val claim = delivery.claim(owner, id).single()
        delivery.finish(claim, SendOutcome.SENT)
        doReturn(midnight.plusSeconds(10)).`when`(clock).instant()
        assertThat(delivery.claim(owner, id)).isEmpty()
        assertThat(
            jdbc
                .sql("SELECT occurrence_date FROM dday_push_job WHERE dday_id=:id")
                .param("id", id)
                .query(java.time.LocalDate::class.java)
                .single(),
        ).isEqualTo(today.plusDays(7))
        doReturn(midnight.minusSeconds(5)).`when`(clock).instant()
        val pending = http.post("/ddays", """{"name":"another private","date":"$today","notificationEnabled":true}""", access)
        assertThat(pending.status).isEqualTo(201)
        val other = UUID.fromString(mapper.readTree(pending.body).path("id").asString())
        doReturn(midnight.plusSeconds(10)).`when`(clock).instant()
        val stale = delivery.claim(owner, other).single()
        assertThat(
            http.put("/ddays/$other", """{"name":"another private","date":"$today","notificationEnabled":false}""", access).status,
        ).isEqualTo(200)
        assertThat(delivery.stillCurrent(stale)).isFalse()
        assertThat(
            jdbc
                .sql("SELECT count(*) FROM dday_push_job WHERE dday_id=:id")
                .param("id", other)
                .query(Long::class.java)
                .single(),
        ).isZero()
    }

    private fun owner(access: String): UUID = UUID.fromString(mapper.readTree(http.get("/user", access).body).path("id").asString())

    private fun login(
        subject: UUID,
        installation: UUID,
    ): Pair<String, String> {
        val json = oauthLoginJson(subject.toString()).dropLast(1) + """, "device":{"installationId":"$installation","platform":"WEB"}}"""
        val response = http.post("/auth/oauth/google", json)
        assertThat(response.status).isEqualTo(200)
        val body = mapper.readTree(response.body)
        return body.path("accessToken").asString() to body.path("refreshToken").asString()
    }
}
