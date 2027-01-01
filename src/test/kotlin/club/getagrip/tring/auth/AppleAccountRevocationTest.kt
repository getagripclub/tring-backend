package club.getagrip.tring.auth

import club.getagrip.tring.status.ConfigurationReason
import club.getagrip.tring.status.ConfigurationState
import club.getagrip.tring.status.ModuleId
import club.getagrip.tring.status.ModuleStatusRegistry
import club.getagrip.tring.status.RuntimeState
import club.getagrip.tring.time.StorageClock
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.content
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestClient
import java.time.Clock

class AppleAccountRevocationTest {
    private val registry =
        ModuleStatusRegistry(StorageClock(Clock.systemUTC()), ApplicationEventPublisher {}).also {
            it.configure(ModuleId.APPLE_REVOCATION, ConfigurationState.VALID, ConfigurationReason.VALIDATED)
        }

    private fun state() =
        registry
            .snapshot()
            .modules
            .single { it.module == ModuleId.APPLE_REVOCATION }
            .runtime

    private val builder = RestClient.builder()
    private val server = MockRestServiceServer.bindTo(builder).build()
    private val verifier = mock(IdTokenVerifier::class.java)
    private val properties =
        OAuthProperties().also {
            it.appleClientIds = "test-client"
            it.appleRevocationClientId = "test-client"
            it.appleRevocationClientSecret = "test-secret"
        }
    private val revocation = AppleAccountRevocation(builder.build(), properties, verifier, moduleStatus = registry)

    @Test
    fun `valid exchanged identity allows revocation of its refresh token`() {
        exchange("owner")
        server
            .expect(requestTo("https://appleid.apple.com/auth/revoke"))
            .andExpect(
                content().string("client_id=test-client&client_secret=test-secret&token=refresh-token&token_type_hint=refresh_token"),
            ).andRespond(withSuccess())
        assertThat(revocation.prepare("owner", "authorization-code").complete()).isEqualTo(OAuthRevocationStatus.REVOKED)
        assertThat(state()).isEqualTo(RuntimeState.UP)
        server.verify()
    }

    @Test
    fun `Apple access token is a fallback when the verified exchange has no refresh token`() {
        server
            .expect(requestTo("https://appleid.apple.com/auth/token"))
            .andRespond(withSuccess("""{"id_token":"signed-id-token","access_token":"access-token"}""", MediaType.APPLICATION_JSON))
        `when`(verifier.verify(OAuthProvider.APPLE, "signed-id-token", setOf("test-client"), null))
            .thenReturn(OAuthIdentity("owner", null, null))
        server
            .expect(requestTo("https://appleid.apple.com/auth/revoke"))
            .andExpect(content().string("client_id=test-client&client_secret=test-secret&token=access-token&token_type_hint=access_token"))
            .andRespond(withSuccess())
        assertThat(revocation.prepare("owner", "authorization-code").complete()).isEqualTo(OAuthRevocationStatus.REVOKED)
        server.verify()
    }

    @Test
    fun `Apple provider refusal after preflight reports manual revocation`() {
        exchange("owner")
        server
            .expect(requestTo("https://appleid.apple.com/auth/revoke"))
            .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE).body("synthetic-private-provider-error"))
        assertThat(revocation.prepare("owner", "authorization-code").complete()).isEqualTo(OAuthRevocationStatus.MANUAL_ACTION_REQUIRED)
        assertThat(state()).isEqualTo(RuntimeState.DOWN)
        server.verify()
    }

    @Test
    fun `Apple invalid exchanged ID token cannot revoke`() {
        exchange("owner")
        `when`(verifier.verify(OAuthProvider.APPLE, "signed-id-token", setOf("test-client"), null))
            .thenThrow(OAuthTokenRejectedException())
        assertThatThrownBy { revocation.prepare("owner", "authorization-code") }
            .isInstanceOf(InvalidOAuthTokenException::class.java)
        server.verify()
    }

    @Test
    fun `mismatched exchanged identity cannot revoke another account`() {
        exchange("different")
        assertThatThrownBy { revocation.prepare("owner", "authorization-code").complete() }
            .isInstanceOf(InvalidOAuthTokenException::class.java)
        server.verify()
    }

    @Test
    fun `consumed authorization grant leaves manual revocation after local deletion`() {
        server
            .expect(requestTo("https://appleid.apple.com/auth/token"))
            .andRespond(withStatus(HttpStatus.BAD_REQUEST).body("""{"error":"invalid_grant"}"""))
        assertThat(revocation.prepare("owner", "authorization-code").complete()).isEqualTo(OAuthRevocationStatus.MANUAL_ACTION_REQUIRED)
        assertThat(state()).isEqualTo(RuntimeState.UNKNOWN)
        server.verify()
    }

    @Test
    fun `missing optional revocation settings return manual without provider request`() {
        val unconfigured = AppleAccountRevocation(builder.build(), properties, verifier, AppleRevocationCredentials("", ""))
        assertThat(unconfigured.prepare("owner", "authorization-code").complete()).isEqualTo(OAuthRevocationStatus.MANUAL_ACTION_REQUIRED)
        server.verify()
    }

    private fun exchange(subject: String) {
        server
            .expect(requestTo("https://appleid.apple.com/auth/token"))
            .andExpect(
                content().string("client_id=test-client&client_secret=test-secret&grant_type=authorization_code&code=authorization-code"),
            ).andRespond(withSuccess("""{"id_token":"signed-id-token","refresh_token":"refresh-token"}""", MediaType.APPLICATION_JSON))
        `when`(verifier.verify(OAuthProvider.APPLE, "signed-id-token", setOf("test-client"), null))
            .thenReturn(OAuthIdentity(subject, null, null))
    }
}
