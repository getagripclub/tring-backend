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
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.header
import org.springframework.test.web.client.match.MockRestRequestMatchers.method
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withException
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestClient
import java.io.IOException
import java.time.Clock

class ProviderAccountRevocationTest {
    private val registry =
        ModuleStatusRegistry(StorageClock(Clock.systemUTC()), ApplicationEventPublisher {}).also {
            it.configure(ModuleId.KAKAO_REVOCATION, ConfigurationState.VALID, ConfigurationReason.VALIDATED)
        }

    private fun state() =
        registry
            .snapshot()
            .modules
            .single { it.module == ModuleId.KAKAO_REVOCATION }
            .runtime

    private val builder = RestClient.builder()
    private val server = MockRestServiceServer.bindTo(builder).build()
    private val http = builder.build()

    @Test
    fun `Kakao authenticates app and profile once then unlinks the same token without duplicate token info`() {
        server
            .expect(requestTo("https://kapi.kakao.com/v1/user/access_token_info"))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header("Authorization", "Bearer synthetic-access"))
            .andRespond(withSuccess("""{"id":123,"app_id":42,"expires_in":60}""", MediaType.APPLICATION_JSON))
        server
            .expect(requestTo("https://kapi.kakao.com/v2/user/me"))
            .andExpect(header("Authorization", "Bearer synthetic-access"))
            .andRespond(withSuccess("""{"id":123}""", MediaType.APPLICATION_JSON))
        server
            .expect(requestTo("https://kapi.kakao.com/v1/user/unlink"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("Authorization", "Bearer synthetic-access"))
            .andRespond(withSuccess("""{"id":123}""", MediaType.APPLICATION_JSON))
        val identity = OAuthProfileClient(http, "42").fetch(OAuthProvider.KAKAO, "synthetic-access")
        val prepared = KakaoAccountRevocation(http, registry).prepare(identity.providerUserId, "synthetic-access")
        assertThat(prepared.complete()).isEqualTo(OAuthRevocationStatus.REVOKED)
        assertThat(state()).isEqualTo(RuntimeState.UP)
        server.verify()
    }

    @Test
    fun `Kakao provider refusal is a manual outcome with no token error detail`() {
        server
            .expect(requestTo("https://kapi.kakao.com/v1/user/unlink"))
            .andRespond(withStatus(HttpStatus.FORBIDDEN).body("synthetic-sensitive-body"))
        assertThat(KakaoAccountRevocation(http, registry).prepare("123", "synthetic-access").complete())
            .isEqualTo(OAuthRevocationStatus.MANUAL_ACTION_REQUIRED)
        assertThat(state()).isEqualTo(RuntimeState.UNKNOWN)
        server.verify()
    }

    @Test
    fun `Kakao unlink transport timeout is manual after validated identity`() {
        server
            .expect(requestTo("https://kapi.kakao.com/v1/user/unlink"))
            .andRespond(withException(IOException("synthetic-timeout")))
        assertThat(KakaoAccountRevocation(http, registry).prepare("123", "synthetic-access").complete())
            .isEqualTo(OAuthRevocationStatus.MANUAL_ACTION_REQUIRED)
        assertThat(state()).isEqualTo(RuntimeState.DOWN)
        server.verify()
    }
}
