package club.getagrip.tring.auth

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import java.util.UUID

class AuthRedactionTest {
    @Test
    fun `incidental string conversion hides credentials but response JSON still contains them`() {
        val marker = "private-canary"
        val user = UserResponse(UUID.randomUUID(), "$marker@example.com", marker, Instant.EPOCH)
        val credentials = TokenResponse("$marker-access", "$marker-refresh", "Bearer", 1800, user)
        val values =
            listOf(
                OAuthLoginRequest(marker, marker, marker),
                AccountDeletionRequest(marker, marker, marker, marker, marker),
                GoogleRevocationCredentials(marker, marker, marker),
                RefreshTokenRequest(marker),
                user,
                credentials,
                OAuthIdentity(marker, marker, marker),
                StoredUser(user.id, marker, marker, Instant.EPOCH),
                StoredSocialAccount(UUID.randomUUID(), user.id, "google", marker, Instant.EPOCH, Instant.EPOCH),
            )
        assertThat(values.map { it.toString() }).allSatisfy { assertThat(it).doesNotContain(marker) }
        val response = JsonMapper.builder().build().readTree(JsonMapper.builder().build().writeValueAsString(credentials))
        assertThat(response.path("accessToken").asString()).isEqualTo("$marker-access")
        assertThat(response.path("refreshToken").asString()).isEqualTo("$marker-refresh")
        assertThat(response.path("user").path("email").asString()).isEqualTo("$marker@example.com")
    }
}
