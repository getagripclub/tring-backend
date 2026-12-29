package club.getagrip.tring.auth

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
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

class ProviderAccountRevocationTest {
    private val builder = RestClient.builder()
    private val server = MockRestServiceServer.bindTo(builder).build()
    private val http = builder.build()

    @Test
    fun `Kakao checks app id and subject before unlinking with the same token`() {
        kakaoInfo(42, 123)
        server
            .expect(requestTo("https://kapi.kakao.com/v1/user/unlink"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("Authorization", "Bearer synthetic-access"))
            .andRespond(withSuccess("""{"id":123}""", MediaType.APPLICATION_JSON))
        val prepared = KakaoAccountRevocation(http, "42").prepare("123", "synthetic-access")
        assertThat(prepared.complete()).isEqualTo(OAuthRevocationStatus.REVOKED)
        server.verify()
    }

    @Test
    fun `Kakao rejects another app without unlinking`() {
        kakaoInfo(99, 123)
        assertThatThrownBy { KakaoAccountRevocation(http, "42").prepare("123", "synthetic-access") }
            .isInstanceOf(InvalidOAuthTokenException::class.java)
        server.verify()
    }

    @Test
    fun `Kakao rejects another subject without unlinking`() {
        kakaoInfo(42, 999)
        assertThatThrownBy { KakaoAccountRevocation(http, "42").prepare("123", "synthetic-access") }
            .isInstanceOf(InvalidOAuthTokenException::class.java)
        server.verify()
    }

    @Test
    fun `Kakao provider refusal is a manual outcome with no token error detail`() {
        kakaoInfo(42, 123)
        server
            .expect(requestTo("https://kapi.kakao.com/v1/user/unlink"))
            .andRespond(withStatus(HttpStatus.FORBIDDEN).body("synthetic-sensitive-body"))
        assertThat(KakaoAccountRevocation(http, "42").prepare("123", "synthetic-access").complete())
            .isEqualTo(OAuthRevocationStatus.MANUAL_ACTION_REQUIRED)
        server.verify()
    }

    @Test
    fun `Kakao timeout during preflight never unlinks`() {
        server
            .expect(requestTo("https://kapi.kakao.com/v1/user/access_token_info"))
            .andRespond(withException(IOException("synthetic-timeout")))
        assertThat(KakaoAccountRevocation(http, "42").prepare("123", "synthetic-access").complete())
            .isEqualTo(OAuthRevocationStatus.MANUAL_ACTION_REQUIRED)
        server.verify()
    }

    private fun kakaoInfo(
        appId: Long,
        subject: Long,
    ) {
        server
            .expect(requestTo("https://kapi.kakao.com/v1/user/access_token_info"))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header("Authorization", "Bearer synthetic-access"))
            .andRespond(withSuccess("""{"id":$subject,"app_id":$appId,"expires_in":60}""", MediaType.APPLICATION_JSON))
    }
}
