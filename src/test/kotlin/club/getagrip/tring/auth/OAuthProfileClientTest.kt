package club.getagrip.tring.auth

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.header
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestClient

class OAuthProfileClientTest {
    @Test
    fun `kakao user profile uses the access token`() {
        val harness = harness()
        kakaoInfo(harness, 42)
        harness.server
            .expect(requestTo("https://kapi.kakao.com/v2/user/me"))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer kakao-token"))
            .andRespond(
                withSuccess(
                    """
                    {
                      "id": 42,
                      "kakao_account": {
                        "email": "A@B.co",
                        "is_email_valid": true,
                        "is_email_verified": true,
                        "profile": {"nickname": "닉"}
                      },
                      "properties": {"nickname": "other"}
                    }
                    """.trimIndent(),
                    MediaType.APPLICATION_JSON,
                ),
            )

        val identity = harness.client.fetch(OAuthProvider.KAKAO, "kakao-token")

        assertThat(identity.providerUserId).isEqualTo("42")
        assertThat(identity.email).isEqualTo("A@B.co")
        assertThat(identity.nickname).isEqualTo("닉")
        harness.server.verify()
    }

    @Test
    fun `kakao drops an unverified email and falls back to the properties nickname`() {
        val harness = harness()
        kakaoInfo(harness, 7)
        harness.server
            .expect(requestTo("https://kapi.kakao.com/v2/user/me"))
            .andRespond(
                withSuccess(
                    """
                    {"id":7,"kakao_account":{"email":"a@b.co","is_email_verified":false},"properties":{"nickname":"prop"}}
                    """.trimIndent(),
                    MediaType.APPLICATION_JSON,
                ),
            )

        val identity = harness.client.fetch(OAuthProvider.KAKAO, "kakao-token")

        assertThat(identity.providerUserId).isEqualTo("7")
        assertThat(identity.email).isNull()
        assertThat(identity.nickname).isEqualTo("prop")
    }

    @Test
    fun `kakao rejects a bad token and reports an outage`() {
        val rejected = harness()
        rejected.server
            .expect(requestTo("https://kapi.kakao.com/v1/user/access_token_info"))
            .andRespond(withStatus(HttpStatus.UNAUTHORIZED))
        assertThatThrownBy { rejected.client.fetch(OAuthProvider.KAKAO, "bad") }
            .isInstanceOf(OAuthTokenRejectedException::class.java)

        val down = harness()
        down.server
            .expect(requestTo("https://kapi.kakao.com/v1/user/access_token_info"))
            .andRespond(withStatus(HttpStatus.BAD_GATEWAY))
        assertThatThrownBy { down.client.fetch(OAuthProvider.KAKAO, "token") }
            .isInstanceOf(OAuthProviderUnavailableException::class.java)
    }

    @Test
    fun `Kakao requires expected numeric app ID before authenticating`() {
        for (config in listOf("", "not-a-number", "0")) {
            val harness = harness(config)
            assertThatThrownBy { harness.client.fetch(OAuthProvider.KAKAO, "kakao-token") }
                .isInstanceOf(OAuthProviderUnavailableException::class.java)
            harness.server.verify()
        }
    }

    @Test
    fun `Kakao rejects foreign application or expired token before profile retrieval`() {
        val foreign = harness()
        kakaoInfo(foreign, 42, appId = 99)
        assertThatThrownBy { foreign.client.fetch(OAuthProvider.KAKAO, "kakao-token") }
            .isInstanceOf(OAuthTokenRejectedException::class.java)
        foreign.server.verify()
        val expired = harness()
        kakaoInfo(expired, 42, expiresIn = 0)
        assertThatThrownBy { expired.client.fetch(OAuthProvider.KAKAO, "kakao-token") }
            .isInstanceOf(OAuthTokenRejectedException::class.java)
        expired.server.verify()
    }

    @Test
    fun `Kakao rejects mismatched token info and profile member IDs`() {
        val harness = harness()
        kakaoInfo(harness, 42)
        harness.server
            .expect(requestTo("https://kapi.kakao.com/v2/user/me"))
            .andRespond(withSuccess("""{"id":99}""", MediaType.APPLICATION_JSON))
        assertThatThrownBy { harness.client.fetch(OAuthProvider.KAKAO, "kakao-token") }
            .isInstanceOf(OAuthTokenRejectedException::class.java)
        harness.server.verify()
    }

    @Test
    fun `Kakao malformed token info and documented internal error are verification outages`() {
        val malformed = harness()
        malformed.server
            .expect(requestTo("https://kapi.kakao.com/v1/user/access_token_info"))
            .andRespond(withSuccess("""{"id":42}""", MediaType.APPLICATION_JSON))
        assertThatThrownBy { malformed.client.fetch(OAuthProvider.KAKAO, "kakao-token") }
            .isInstanceOf(OAuthProviderUnavailableException::class.java)
        malformed.server.verify()
        val internal = harness()
        internal.server
            .expect(requestTo("https://kapi.kakao.com/v1/user/access_token_info"))
            .andRespond(withStatus(HttpStatus.BAD_REQUEST).body("""{"code":-1,"msg":"synthetic-private-error"}"""))
        assertThatThrownBy { internal.client.fetch(OAuthProvider.KAKAO, "kakao-token") }
            .isInstanceOf(OAuthProviderUnavailableException::class.java)
        internal.server.verify()
    }

    @Test
    fun `naver profile reads id email and nickname`() {
        val harness = harness()
        harness.server
            .expect(requestTo("https://openapi.naver.com/v1/nid/me"))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer naver-token"))
            .andRespond(
                withSuccess(
                    """
                    {"resultcode":"00","message":"success","response":{"id":"naver-id","nickname":"","name":"네이버","email":"n@example.com"}}
                    """.trimIndent(),
                    MediaType.APPLICATION_JSON,
                ),
            )

        val identity = harness.client.fetch(OAuthProvider.NAVER, "naver-token")

        assertThat(identity.providerUserId).isEqualTo("naver-id")
        assertThat(identity.email).isEqualTo("n@example.com")
        assertThat(identity.nickname).isEqualTo("네이버")
        harness.server.verify()
    }

    @Test
    fun `naver error result is an invalid token`() {
        val harness = harness()
        harness.server
            .expect(requestTo("https://openapi.naver.com/v1/nid/me"))
            .andRespond(
                withSuccess(
                    """{"resultcode":"024","message":"Authentication failed"}""",
                    MediaType.APPLICATION_JSON,
                ),
            )

        assertThatThrownBy { harness.client.fetch(OAuthProvider.NAVER, "bad") }
            .isInstanceOf(OAuthTokenRejectedException::class.java)
    }

    private fun kakaoInfo(
        harness: Harness,
        member: Long,
        appId: Long = 42,
        expiresIn: Int = 60,
    ) {
        harness.server
            .expect(requestTo("https://kapi.kakao.com/v1/user/access_token_info"))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer kakao-token"))
            .andRespond(withSuccess("""{"id":$member,"app_id":$appId,"expires_in":$expiresIn}""", MediaType.APPLICATION_JSON))
    }

    private fun harness(kakaoAppId: String = "42"): Harness {
        val builder = RestClient.builder()
        val server = MockRestServiceServer.bindTo(builder).build()
        return Harness(OAuthProfileClient(builder.build(), kakaoAppId), server)
    }

    private class Harness(
        val client: OAuthProfileClient,
        val server: MockRestServiceServer,
    )
}
