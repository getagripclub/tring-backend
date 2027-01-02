package club.getagrip.tring.auth

import club.getagrip.tring.status.ConfigurationReason
import club.getagrip.tring.status.ConfigurationState
import club.getagrip.tring.status.ModuleId
import club.getagrip.tring.status.ModuleStatusRegistry
import club.getagrip.tring.status.RuntimeState
import club.getagrip.tring.time.StorageClock
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.content
import org.springframework.test.web.client.match.MockRestRequestMatchers.method
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestClient
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Date

class GoogleAccountRevocationTest {
    private val clock = Clock.fixed(Instant.parse("2027-01-01T00:00:00Z"), ZoneOffset.UTC)
    private val keys =
        mock(JwksKeySource::class.java).also {
            `when`(it.rsaKey(OAuthProvider.GOOGLE, "fixture", false)).thenReturn(key.toRSAPublicKey())
        }
    private val registry =
        ModuleStatusRegistry(StorageClock(clock), ApplicationEventPublisher {}).also {
            it.configure(ModuleId.GOOGLE_REVOCATION, ConfigurationState.VALID, ConfigurationReason.VALIDATED)
        }
    private val builder = RestClient.builder()
    private val server = MockRestServiceServer.bindTo(builder).build()
    private val properties =
        OAuthProperties().apply {
            googleClientIds = "server-client,native-client"
            googleRevocationClientId = "server-client"
            googleRevocationClientSecret = "fixture-secret"
        }

    private fun service(credentials: GoogleRevocationCredentials = GoogleRevocationCredentials("server-client", "fixture-secret")) =
        GoogleAccountRevocation(builder.build(), properties, IdTokenVerifier(keys, clock), credentials, registry)

    private fun state() =
        registry
            .snapshot()
            .modules
            .single { it.module == ModuleId.GOOGLE_REVOCATION }
            .runtime

    @Test
    fun `only a verified code exchange token is revoked and only when completed`() {
        exchange(signed(), refresh = true)
        val action = service().prepare("owner", "fresh-code")
        server.verify()
        server.reset()
        server
            .expect(requestTo(REVOKE))
            .andExpect(method(HttpMethod.POST))
            .andExpect(content().string("token=fixture-refresh"))
            .andRespond(withSuccess())
        assertThat(state()).isEqualTo(RuntimeState.UNKNOWN)
        assertThat(action.complete()).isEqualTo(OAuthRevocationStatus.REVOKED)
        assertThat(state()).isEqualTo(RuntimeState.UP)
        server.verify()
    }

    @Test
    fun `access token fallback is from the verified server exchange and exact 200 required`() {
        exchange(signed(), refresh = false)
        server
            .expect(requestTo(REVOKE))
            .andExpect(content().string("token=fixture-access"))
            .andRespond(withStatus(HttpStatus.NO_CONTENT))
        assertThat(service().prepare("owner", "fresh-code").complete()).isEqualTo(OAuthRevocationStatus.MANUAL_ACTION_REQUIRED)
        assertThat(state()).isEqualTo(RuntimeState.DOWN)
        server.verify()
    }

    @Test
    fun `wrong subject issuer audience and multiple audiences are rejected before revoke`() {
        for (token in listOf(
            signed(subject = "another"),
            signed(issuer = "https://other.example"),
            signed(audience = listOf("native-client")),
            signed(audience = listOf("server-client", "foreign-client")),
        )) {
            server.reset()
            exchange(token)
            assertThatThrownBy { service().prepare("owner", "fresh-code") }.isInstanceOf(InvalidOAuthTokenException::class.java)
            server.verify()
        }
    }

    @Test
    fun `missing code is legacy client outcome and malformed code or unsafe settings never exchange`() {
        assertThat(service().prepare("owner", null).complete()).isEqualTo(OAuthRevocationStatus.CLIENT_ACTION_REQUIRED)
        assertThat(service().prepare("owner", "bad code").complete()).isEqualTo(OAuthRevocationStatus.MANUAL_ACTION_REQUIRED)
        assertThat(service(GoogleRevocationCredentials("foreign-client", "fixture-secret")).prepare("owner", "fresh-code").complete())
            .isEqualTo(OAuthRevocationStatus.MANUAL_ACTION_REQUIRED)
        assertThat(service(GoogleRevocationCredentials("server-client", "")).prepare("owner", "fresh-code").complete())
            .isEqualTo(OAuthRevocationStatus.MANUAL_ACTION_REQUIRED)
        val unsafe = GoogleRevocationCredentials("server-client", "fixture-secret", "http://bad.example")
        assertThat(service(unsafe).prepare("owner", "fresh-code").complete())
            .isEqualTo(OAuthRevocationStatus.MANUAL_ACTION_REQUIRED)
        assertThat(state()).isEqualTo(RuntimeState.UNKNOWN)
        server.verify()
    }

    @Test
    fun `consumed code is not an outage but provider failures and malformed exchange are`() {
        server.expect(requestTo(TOKEN)).andRespond(withStatus(HttpStatus.BAD_REQUEST).body("""{"error":"invalid_grant"}"""))
        assertThat(service().prepare("owner", "fresh-code").complete()).isEqualTo(OAuthRevocationStatus.MANUAL_ACTION_REQUIRED)
        assertThat(state()).isEqualTo(RuntimeState.UNKNOWN)
        server.verify()
        server.reset()
        val malformed = """{"id_token":123,"access_token":"private"}"""
        server.expect(requestTo(TOKEN)).andRespond(withSuccess(malformed, MediaType.APPLICATION_JSON))
        assertThat(service().prepare("owner", "fresh-code").complete()).isEqualTo(OAuthRevocationStatus.MANUAL_ACTION_REQUIRED)
        assertThat(state()).isEqualTo(RuntimeState.DOWN)
        server.verify()
    }

    @Test
    fun `invalid client and revoked endpoint unavailable have safe status only`() {
        server.expect(requestTo(TOKEN)).andRespond(
            withStatus(HttpStatus.BAD_REQUEST).body("""{"error":"invalid_client","error_description":"fixture-private"}"""),
        )
        assertThat(service().prepare("owner", "fresh-code").complete()).isEqualTo(OAuthRevocationStatus.MANUAL_ACTION_REQUIRED)
        assertThat(state()).isEqualTo(RuntimeState.DOWN)
        assertThat(registry.snapshot().toString()).doesNotContain("fixture-private")
        server.verify()
        server.reset()
        exchange(signed())
        server.expect(requestTo(REVOKE)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE).body("fixture-private"))
        assertThat(service().prepare("owner", "fresh-code").complete()).isEqualTo(OAuthRevocationStatus.MANUAL_ACTION_REQUIRED)
        assertThat(state()).isEqualTo(RuntimeState.DOWN)
        server.verify()
    }

    private fun exchange(
        idToken: String,
        refresh: Boolean = true,
    ) {
        val refreshField = if (refresh) ""","refresh_token":"fixture-refresh"""" else ""
        val payload = """{"id_token":"$idToken","access_token":"fixture-access"$refreshField}"""
        server
            .expect(requestTo(TOKEN))
            .andExpect(method(HttpMethod.POST))
            .andExpect(
                content().string(
                    "client_id=server-client&client_secret=fixture-secret&" +
                        "grant_type=authorization_code&code=fresh-code&redirect_uri=",
                ),
            ).andRespond(withSuccess(payload, MediaType.APPLICATION_JSON))
    }

    private fun signed(
        subject: String = "owner",
        issuer: String = "https://accounts.google.com",
        audience: List<String> = listOf("server-client"),
    ): String {
        val header = JWSHeader.Builder(JWSAlgorithm.RS256).keyID("fixture").build()
        val claims =
            JWTClaimsSet
                .Builder()
                .subject(subject)
                .issuer(issuer)
                .audience(audience)
                .issueTime(Date.from(clock.instant()))
                .expirationTime(Date.from(clock.instant().plusSeconds(300)))
                .build()
        val jwt = SignedJWT(header, claims)
        jwt.sign(RSASSASigner(key))
        return jwt.serialize()
    }

    private companion object {
        val key = RSAKeyGenerator(2048).keyID("fixture").generate()
        const val TOKEN = "https://oauth2.googleapis.com/token"
        const val REVOKE = "https://oauth2.googleapis.com/revoke"
    }
}
