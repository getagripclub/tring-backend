package club.getagrip.tring.auth

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.header
import org.springframework.test.web.client.match.MockRestRequestMatchers.method
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestClient
import tools.jackson.databind.json.JsonMapper

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class KakaoBoundWithdrawalEndpointTest(
    @Autowired private val harness: KakaoHarness,
    @Autowired private val jdbc: JdbcClient,
) {
    @field:LocalServerPort
    var port: Int = 0

    @Test
    fun `real Kakao verifier rejects foreign app and outage before delete then unlinks once after verified withdrawal`() {
        val http = AuthHttp(port)
        val mapper = JsonMapper.builder().build()
        harness.info("wrong-login", app = 99)
        harness.info("valid-login", app = 42)
        harness.profile("valid-login")
        harness.info("wrong-withdrawal", app = 99)
        harness.server
            .expect(requestTo(INFO))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer outage"))
            .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE))
        harness.info("valid-withdrawal", app = 42)
        harness.profile("valid-withdrawal")
        harness.server
            .expect(requestTo("https://kapi.kakao.com/v1/user/unlink"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer valid-withdrawal"))
            .andRespond(withSuccess("""{"id":123}""", MediaType.APPLICATION_JSON))

        assertThat(http.post("/auth/oauth/kakao", """{"token":"wrong-login"}""").status).isEqualTo(401)
        assertThat(jdbc.sql("SELECT COUNT(*) FROM app_user").query(Long::class.java).single()).isZero()
        val login = http.post("/auth/oauth/kakao", """{"token":"valid-login"}""")
        assertThat(login.status).isEqualTo(200)
        val access = mapper.readTree(login.body).path("accessToken").asString()
        assertThat(http.deleteJson("/user", """{"provider":"kakao","token":"wrong-withdrawal"}""", access).status).isEqualTo(401)
        assertThat(http.get("/user", access).status).isEqualTo(200)
        assertThat(http.deleteJson("/user", """{"provider":"kakao","token":"outage"}""", access).status).isEqualTo(503)
        assertThat(http.get("/user", access).status).isEqualTo(200)

        val deleted = http.deleteJson("/user", """{"provider":"kakao","token":"valid-withdrawal"}""", access)
        assertThat(deleted.status).isEqualTo(204)
        assertThat(deleted.oauthRevocationStatus).isEqualTo("revoked")
        assertThat(jdbc.sql("SELECT COUNT(*) FROM app_user").query(Long::class.java).single()).isZero()
        assertThat(http.get("/user", access).status).isEqualTo(401)
        harness.server.verify()
    }

    class KakaoHarness {
        private val builder = RestClient.builder()
        val server = MockRestServiceServer.bindTo(builder).build()
        val http = builder.build()

        fun info(
            token: String,
            app: Int,
        ) {
            server
                .expect(requestTo(INFO))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                .andRespond(withSuccess("""{"id":123,"app_id":$app,"expires_in":60}""", MediaType.APPLICATION_JSON))
        }

        fun profile(token: String) {
            server
                .expect(requestTo("https://kapi.kakao.com/v2/user/me"))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                .andRespond(withSuccess("""{"id":123}""", MediaType.APPLICATION_JSON))
        }
    }

    @TestConfiguration
    class Config {
        @Bean
        fun kakaoHarness() = KakaoHarness()

        @Bean
        @Primary
        fun realKakaoVerifier(harness: KakaoHarness): OAuthIdentityVerifier =
            RemoteOAuthIdentityVerifier(mock(IdTokenVerifier::class.java), OAuthProfileClient(harness.http, "42"))

        @Bean
        @Primary
        fun mockHttpKakaoRevocation(harness: KakaoHarness) = KakaoAccountRevocation(harness.http)
    }

    private companion object {
        const val INFO = "https://kapi.kakao.com/v1/user/access_token_info"
    }
}
