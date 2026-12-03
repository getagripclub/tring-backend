package club.getagrip.dday.auth

import club.getagrip.dday.auth.config.OAuthProperties
import club.getagrip.dday.auth.domain.OAuthProvider
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class OAuthPropertiesTest {
    @Test
    fun `client ids are trimmed and a blank list is not configured`() {
        val properties =
            OAuthProperties().apply {
                googleClientIds = " a, b, a , ,"
                appleClientIds = "   "
                kakaoClientIds = "kakao-key"
                naverClientIds = ""
            }

        assertThat(properties.clientIds(OAuthProvider.GOOGLE)).containsExactlyInAnyOrder("a", "b")
        assertThat(properties.isConfigured(OAuthProvider.GOOGLE)).isTrue()
        assertThat(properties.isConfigured(OAuthProvider.APPLE)).isFalse()
        assertThat(properties.clientIds(OAuthProvider.KAKAO)).containsExactly("kakao-key")
        assertThat(properties.isConfigured(OAuthProvider.NAVER)).isFalse()
    }
}
