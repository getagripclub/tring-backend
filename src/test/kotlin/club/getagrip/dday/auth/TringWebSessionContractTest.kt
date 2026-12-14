package club.getagrip.dday.auth

import club.getagrip.dday.time.StorageClock
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.web.client.RestClient
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

private const val WEB_ORIGIN = "https://tring-web.example.test"
private const val COOKIE_NAME = "__Host-tring-session"
private const val HANDOFF_PATH = "/auth/web/handoffs"
private const val SESSION_PATH = "/auth/web/session"
private const val TEST_DATE = "2026-12-14"
private val TEST_START: Instant = Instant.parse("2026-12-14T00:00:00Z")
private val credentialFormat = Regex("[A-Za-z0-9_-]{43}")

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["dday.auth.web-origin=$WEB_ORIGIN"],
)
class TringWebSessionContractTest(
    @Autowired private val clock: ContractClock,
) {
    @field:LocalServerPort
    var port: Int = 0

    private val http by lazy { WebSessionHttp(port) }

    @BeforeEach
    fun resetClock() {
        clock.reset()
    }

    @Test
    fun `an exchanged browser session uses the same account and preserves data isolation`() {
        val owner = http.login()
        val other = http.login()
        val ownerCookie = openSession(owner)
        val otherCookie = openSession(other)

        val webOwner =
            http
                .request(HttpMethod.GET, "/users/me", cookie = ownerCookie)
                .requireStatus(200)
                .requireNoStore()
                .json()
        val nativeOwner = http.request(HttpMethod.GET, "/users/me", authorization = owner.authorization).requireStatus(200).json()
        assertThat(webOwner.path("id").asString()).isEqualTo(owner.id)
        assertThat(nativeOwner.path("id").asString()).isEqualTo(owner.id)

        val id = createDday(ownerCookie)
        val list =
            http
                .request(HttpMethod.GET, "/ddays", cookie = ownerCookie)
                .requireStatus(200)
                .requireNoStore()
                .json()
        val schedule = http.request(HttpMethod.GET, "/schedules?year=2026&month=12", cookie = ownerCookie).requireStatus(200).json()
        assertThat(ddayIds(list.path("content"))).containsExactly(id)
        assertThat(ddayIds(schedule.path("ddays"))).containsExactly(id)

        val otherList = http.request(HttpMethod.GET, "/ddays", cookie = otherCookie).requireStatus(200).json()
        val otherSchedule = http.request(HttpMethod.GET, "/schedules?year=2026&month=12", cookie = otherCookie).requireStatus(200).json()
        assertThat(otherList.path("content").size()).isZero()
        assertThat(otherSchedule.path("ddays").size()).isZero()
        http.request(HttpMethod.GET, "/ddays/$id", cookie = otherCookie).requireStatus(404)
        http.request(HttpMethod.DELETE, "/ddays/$id", cookie = otherCookie, origin = WEB_ORIGIN).requireStatus(404)

        http
            .request(HttpMethod.PUT, "/ddays/$id", ddayBody("Edited"), cookie = ownerCookie, origin = WEB_ORIGIN)
            .requireStatus(200)
        val nativeDetail = http.request(HttpMethod.GET, "/ddays/$id", authorization = owner.authorization).requireStatus(200).json()
        assertThat(nativeDetail.path("name").asString()).isEqualTo("Edited")
        http.request(HttpMethod.DELETE, "/ddays/$id", cookie = ownerCookie, origin = WEB_ORIGIN).requireStatus(204)
        http.request(HttpMethod.GET, "/ddays/$id", cookie = ownerCookie).requireStatus(404)
    }

    @Test
    fun `native Bearer remains required for handoff and explicit authorization takes precedence`() {
        val owner = http.login()
        val other = http.login()
        val cookie = openSession(owner)
        val verifier = newVerifier()

        http
            .request(HttpMethod.POST, HANDOFF_PATH, json("challenge" to challenge(verifier)), cookie = cookie, origin = WEB_ORIGIN)
            .requireStatus(401)
            .requireNoCookie()

        for (header in listOf("Bearer fixture-invalid", "Basic Zml4dHVyZQ==")) {
            http.request(HttpMethod.GET, "/users/me", authorization = header, cookie = cookie).requireStatus(401)
        }

        val result = http.request(HttpMethod.GET, "/users/me", authorization = other.authorization, cookie = cookie).requireStatus(200)
        assertThat(result.json().path("id").asString()).isEqualTo(other.id)

        val nativeWrite =
            http
                .request(
                    HttpMethod.POST,
                    "/ddays",
                    ddayBody("Native"),
                    authorization = other.authorization,
                ).requireStatus(201)
        assertThat(nativeWrite.json().path("name").asString()).isEqualTo("Native")
    }

    @Test
    fun `exchange and cookie mutations require the exact configured browser origin`() {
        val native = http.login()
        val handoff = issueCode(native)
        val rejectedOrigins = listOf(null, "http://tring-web.example.test", "$WEB_ORIGIN:444", "https://tring-web.example.test.other.test")

        for (origin in rejectedOrigins) {
            exchange(handoff, origin = origin).requireStatus(403).requireNoCookie().requireSecretFree(handoff.code, handoff.verifier)
        }

        val cookie = exchange(handoff).requireStatus(204).sessionCookie()
        val id = createDday(cookie)
        for (origin in rejectedOrigins) {
            http.request(HttpMethod.POST, "/ddays", ddayBody("Rejected"), cookie = cookie, origin = origin).requireStatus(403)
            http.request(HttpMethod.PUT, "/ddays/$id", ddayBody("Rejected"), cookie = cookie, origin = origin).requireStatus(403)
            http.request(HttpMethod.DELETE, "/ddays/$id", cookie = cookie, origin = origin).requireStatus(403)
            http.request(HttpMethod.DELETE, SESSION_PATH, cookie = cookie, origin = origin).requireStatus(403).requireNoCookie()
        }

        val detail = http.request(HttpMethod.GET, "/ddays/$id", cookie = cookie).requireStatus(200)
        val list = http.request(HttpMethod.GET, "/ddays", cookie = cookie).requireStatus(200)
        assertThat(detail.json().path("name").asString()).isEqualTo("Web item")
        assertThat(list.json().path("content").size()).isEqualTo(1)
    }

    @Test
    fun `wrong proofs are rejected and successful codes cannot be replayed`() {
        val native = http.login()
        val handoff = issueCode(native)
        val wrong = newVerifier()
        val malformed = json("code" to handoff.code, "verifier" to "short")

        http
            .request(HttpMethod.POST, SESSION_PATH, malformed, origin = WEB_ORIGIN)
            .requireStatus(400)
            .requireNoCookie()
            .requireSecretFree(handoff.code)
        exchange(handoff, verifier = wrong).requireStatus(401).requireNoCookie().requireSecretFree(handoff.code, wrong)

        exchange(handoff).requireStatus(204).sessionCookie()
        exchange(handoff).requireStatus(401).requireNoCookie().requireSecretFree(handoff.code, handoff.verifier)
    }

    @Test
    fun `an account switch replaces only the session in the submitted cookie`() {
        val first = http.login()
        val second = http.login()
        val original = openSession(first)
        val independent = openSession(first)

        val switched = exchange(issueCode(second), previousCookie = original).requireStatus(204).sessionCookie()

        assertThat(switched != original).isTrue()
        assertThat(browserUser(switched)).isEqualTo(second.id)
        http.request(HttpMethod.GET, "/users/me", cookie = original).requireStatus(401)
        assertThat(browserUser(independent)).isEqualTo(first.id)
    }

    @Test
    fun `concurrent exchange of the same code succeeds once`() {
        val handoff = issueCode(http.login())
        val simultaneous = CyclicBarrier(2)
        val workers = Executors.newFixedThreadPool(2)
        try {
            val exchanges =
                List(2) {
                    workers.submit<WebResponse> {
                        simultaneous.await(10, TimeUnit.SECONDS)
                        exchange(handoff)
                    }
                }.map { it.get(15, TimeUnit.SECONDS) }

            assertThat(exchanges.map { it.status }).containsExactlyInAnyOrder(204, 401)
            exchanges.single { it.status == 204 }.sessionCookie()
            exchanges.single { it.status == 401 }.requireNoCookie().requireSecretFree(handoff.code, handoff.verifier)
        } finally {
            workers.shutdownNow()
        }
    }

    @Test
    fun `expiry is enforced server side for codes and cookies`() {
        val native = http.login()
        val expired = issueCode(native)
        clock.advance(Duration.ofSeconds(60))
        exchange(expired).requireStatus(401).requireNoCookie().requireSecretFree(expired.code, expired.verifier)

        val cookie = openSession(native)
        clock.advance(Duration.ofDays(14))
        http.request(HttpMethod.GET, "/users/me", cookie = cookie).requireStatus(401)
    }

    @Test
    fun `logout clears the cookie, revokes the session, and can repeat`() {
        val native = http.login()
        val cookie = openSession(native)

        val first = http.request(HttpMethod.DELETE, SESSION_PATH, cookie = cookie, origin = WEB_ORIGIN).requireStatus(204)
        first.requireNoStore().requireClearedCookie()
        http.request(HttpMethod.GET, "/users/me", cookie = cookie).requireStatus(401)

        http.request(HttpMethod.DELETE, SESSION_PATH, cookie = cookie, origin = WEB_ORIGIN).requireStatus(204).requireClearedCookie()
        http.request(HttpMethod.GET, "/users/me", authorization = native.authorization).requireStatus(200)
    }

    private fun issueCode(account: NativeAccount): Handoff {
        val verifier = newVerifier()
        val issued =
            http
                .request(HttpMethod.POST, HANDOFF_PATH, json("challenge" to challenge(verifier)), authorization = account.authorization)
                .requireStatus(201)
                .requireNoStore()
                .requireNoCookie()
                .requireSecretFree(account.authorization.removePrefix("Bearer "), verifier)
        val code = issued.json().path("code").asString()
        assertThat(credentialFormat.matches(code)).isTrue()
        return Handoff(code, verifier)
    }

    private fun exchange(
        handoff: Handoff,
        verifier: String = handoff.verifier,
        origin: String? = WEB_ORIGIN,
        previousCookie: String? = null,
    ): WebResponse =
        http.request(
            HttpMethod.POST,
            SESSION_PATH,
            json("code" to handoff.code, "verifier" to verifier),
            cookie = previousCookie,
            origin = origin,
        )

    private fun openSession(account: NativeAccount): String =
        exchange(issueCode(account)).requireStatus(204).requireNoStore().sessionCookie()

    private fun browserUser(cookie: String): String =
        http
            .request(HttpMethod.GET, "/users/me", cookie = cookie)
            .requireStatus(200)
            .json()
            .path("id")
            .asString()

    private fun createDday(cookie: String): String =
        http
            .request(HttpMethod.POST, "/ddays", ddayBody("Web item"), cookie = cookie, origin = WEB_ORIGIN)
            .requireStatus(201)
            .json()
            .path("id")
            .asString()

    @TestConfiguration
    class ClockConfig {
        @Bean
        fun contractClock(): ContractClock = ContractClock()

        @Bean
        @Primary
        fun contractStorageClock(clock: ContractClock): StorageClock = StorageClock(clock.asClock())
    }

    class ContractClock {
        private val time = AtomicReference(TEST_START)

        fun asClock(): Clock =
            object : Clock() {
                override fun getZone(): ZoneId = ZoneOffset.UTC

                override fun withZone(zone: ZoneId): Clock = this

                override fun instant(): Instant = time.get()
            }

        fun advance(duration: Duration) {
            time.updateAndGet { it.plus(duration) }
        }

        fun reset() {
            time.set(TEST_START)
        }
    }
}

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["dday.auth.web-origin="],
)
class TringWebSessionDisabledTest {
    @field:LocalServerPort
    var port: Int = 0

    @Test
    fun `a blank web origin disables the web endpoints while native auth works`() {
        val http = WebSessionHttp(port)
        val native = http.login()
        val verifier = newVerifier()

        http
            .request(HttpMethod.POST, HANDOFF_PATH, json("challenge" to challenge(verifier)), authorization = native.authorization)
            .requireStatus(404)
            .requireNoCookie()
        http
            .request(HttpMethod.POST, SESSION_PATH, json("code" to newVerifier(), "verifier" to verifier), origin = WEB_ORIGIN)
            .requireStatus(404)
            .requireNoCookie()
        http.request(HttpMethod.DELETE, SESSION_PATH, origin = WEB_ORIGIN).requireStatus(404).requireNoCookie()
        http.request(HttpMethod.GET, "/users/me", authorization = native.authorization).requireStatus(200)
    }
}

private val mapper = JsonMapper.builder().build()
private val random = SecureRandom()
private val base64 = Base64.getUrlEncoder().withoutPadding()

private fun newVerifier(): String = base64.encodeToString(ByteArray(32).also(random::nextBytes))

private fun challenge(verifier: String): String =
    base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

private fun json(vararg fields: Pair<String, String>): String = mapper.writeValueAsString(fields.toMap())

private fun ddayBody(name: String): String = json("name" to name, "date" to TEST_DATE)

private fun ddayIds(items: JsonNode): List<String> = (0 until items.size()).map { items.get(it).path("id").asString() }

private data class Handoff(
    val code: String,
    val verifier: String,
)

private data class NativeAccount(
    val id: String,
    val authorization: String,
)

private data class WebResponse(
    val status: Int,
    val body: String,
    val headers: HttpHeaders,
) {
    fun json(): JsonNode = mapper.readTree(body)

    fun requireStatus(expected: Int): WebResponse = apply { assertThat(status).isEqualTo(expected) }

    fun requireNoStore(): WebResponse =
        apply {
            val directives =
                headers
                    .getFirst(HttpHeaders.CACHE_CONTROL)
                    .orEmpty()
                    .split(',')
                    .map(String::trim)
            assertThat(directives).contains("no-store")
        }

    fun requireNoCookie(): WebResponse = apply { assertThat(headers.getFirst(HttpHeaders.SET_COOKIE) == null).isTrue() }

    fun requireSecretFree(vararg values: String): WebResponse =
        apply {
            for (value in values) assertThat(body.contains(value)).isFalse()
        }

    fun requireClearedCookie() {
        val parts = cookieParts()
        assertThat(parts.first() == "$COOKIE_NAME=").isTrue()
        assertThat(parts.drop(1).map(String::lowercase)).contains("max-age=0", "path=/", "secure", "httponly", "samesite=strict")
    }

    fun sessionCookie(): String {
        assertThat(body.isEmpty()).isTrue()
        val parts = cookieParts()
        val pair = parts.first()
        val attributes = parts.drop(1).map(String::lowercase)
        assertThat(pair.substringBefore('=')).isEqualTo(COOKIE_NAME)
        assertThat(credentialFormat.matches(pair.substringAfter('=', ""))).isTrue()
        assertThat(attributes).contains("secure", "httponly", "samesite=strict", "path=/", "max-age=1209600")
        assertThat(attributes.none { it.startsWith("domain=") }).isTrue()
        return pair
    }

    private fun cookieParts(): List<String> =
        checkNotNull(headers.getFirst(HttpHeaders.SET_COOKIE)) { "Expected a web session Set-Cookie header" }
            .split(';')
            .map(String::trim)
}

private class WebSessionHttp(
    port: Int,
) {
    private val client = RestClient.builder().baseUrl("http://127.0.0.1:$port").build()

    fun login(): NativeAccount {
        val response = request(HttpMethod.POST, "/auth/oauth/google", oauthLoginJson("web-session-${UUID.randomUUID()}"))
        val token = response.requireStatus(200).requireNoCookie().json()
        return NativeAccount(token.path("user").path("id").asString(), "Bearer ${token.path("accessToken").asString()}")
    }

    fun request(
        method: HttpMethod,
        path: String,
        body: String? = null,
        authorization: String? = null,
        cookie: String? = null,
        origin: String? = null,
    ): WebResponse {
        val request =
            client.method(method).uri(path).headers { headers ->
                if (body != null) headers.contentType = MediaType.APPLICATION_JSON
                if (authorization != null) headers.set(HttpHeaders.AUTHORIZATION, authorization)
                if (cookie != null) headers.set(HttpHeaders.COOKIE, cookie)
                if (origin != null) headers.set(HttpHeaders.ORIGIN, origin)
            }
        val requestWithBody = if (body != null) request.body(body) else request
        return requestWithBody.exchange { _, response ->
            WebResponse(response.statusCode.value(), response.bodyTo(String::class.java) ?: "", response.headers)
        }
    }
}
