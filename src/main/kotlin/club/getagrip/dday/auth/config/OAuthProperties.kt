package club.getagrip.dday.auth.config

import club.getagrip.dday.auth.domain.OAuthProvider
import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties(prefix = "dday.auth.oauth")
class OAuthProperties {
    var googleClientIds: String = ""
    var appleClientIds: String = ""
    var kakaoClientIds: String = ""
    var naverClientIds: String = ""

    fun clientIds(provider: OAuthProvider): Set<String> =
        raw(provider)
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()

    fun isConfigured(provider: OAuthProvider): Boolean = clientIds(provider).isNotEmpty()

    private fun raw(provider: OAuthProvider): String =
        when (provider) {
            OAuthProvider.GOOGLE -> googleClientIds
            OAuthProvider.APPLE -> appleClientIds
            OAuthProvider.KAKAO -> kakaoClientIds
            OAuthProvider.NAVER -> naverClientIds
        }
}
