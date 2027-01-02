package club.getagrip.tring.auth

import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties(prefix = "tring.auth.oauth")
class OAuthProperties {
    var googleClientIds: String = ""
    var googleRevocationClientId: String = ""
    var googleRevocationClientSecret: String = ""
    var googleRevocationRedirectUri: String = ""
    var appleClientIds: String = ""
    var appleRevocationClientId: String = ""
    var appleRevocationClientSecret: String = ""
    var appleRevocationTeamId: String = ""
    var appleRevocationKeyId: String = ""
    var appleRevocationPrivateKeyBase64: String = ""
    var kakaoAppId: String = ""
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
