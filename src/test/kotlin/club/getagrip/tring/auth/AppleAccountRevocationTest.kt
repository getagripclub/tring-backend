package club.getagrip.tring.auth

import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.content
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestClient

class AppleAccountRevocationTest {
    private val builder = RestClient.builder()
    private val server = MockRestServiceServer.bindTo(builder).build()
    private val verifier = mock(IdTokenVerifier::class.java)
    private val properties =
        OAuthProperties().also {
            it.appleClientIds = "test-client"
            it.appleRevocationClientId = "test-client"
            it.appleRevocationClientSecret = "test-secret"
        }
    private val revocation = AppleAccountRevocation(builder.build(), properties, verifier)

    @Test
    fun `valid exchanged identity allows revocation of its refresh token`() {
        exchange("owner")
        server
            .expect(requestTo("https://appleid.apple.com/auth/revoke"))
            .andExpect(
                content().string("client_id=test-client&client_secret=test-secret&token=refresh-token&token_type_hint=refresh_token"),
            ).andRespond(withSuccess())
        revocation.revoke("owner", "authorization-code")
        server.verify()
    }

    @Test
    fun `mismatched exchanged identity cannot revoke another account`() {
        exchange("different")
        assertThatThrownBy { revocation.revoke("owner", "authorization-code") }
            .isInstanceOf(InvalidOAuthTokenException::class.java)
        server.verify()
    }

    @Test
    fun `consumed authorization grant must be replaced`() {
        server
            .expect(requestTo("https://appleid.apple.com/auth/token"))
            .andRespond(withStatus(HttpStatus.BAD_REQUEST).body("""{"error":"invalid_grant"}"""))
        assertThatThrownBy { revocation.revoke("owner", "authorization-code") }
            .isInstanceOf(InvalidOAuthTokenException::class.java)
        server.verify()
    }

    @Test
    fun `missing optional revocation settings fail closed before any provider request`() {
        val unconfigured = AppleAccountRevocation(builder.build(), properties, verifier, AppleRevocationCredentials("", ""))
        assertThatThrownBy { unconfigured.revoke("owner", "authorization-code") }
            .isInstanceOf(AppleRevocationUnavailableException::class.java)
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
