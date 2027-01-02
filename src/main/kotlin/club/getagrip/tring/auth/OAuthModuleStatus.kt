package club.getagrip.tring.auth

import club.getagrip.tring.status.ConfigurationReason
import club.getagrip.tring.status.ConfigurationState
import club.getagrip.tring.status.ModuleId
import club.getagrip.tring.status.ModuleStatusRegistry
import club.getagrip.tring.time.StorageClock
import org.springframework.core.env.Environment
import org.springframework.stereotype.Component

internal val OAuthProvider.loginModule: ModuleId
    get() =
        when (this) {
            OAuthProvider.GOOGLE -> ModuleId.GOOGLE_LOGIN
            OAuthProvider.APPLE -> ModuleId.APPLE_LOGIN
            OAuthProvider.KAKAO -> ModuleId.KAKAO_LOGIN
            OAuthProvider.NAVER -> ModuleId.NAVER_LOGIN
        }

@Component
internal class OAuthModuleStatus(
    registry: ModuleStatusRegistry,
    properties: OAuthProperties,
    environment: Environment,
    clock: StorageClock,
) {
    init {
        for (provider in OAuthProvider.entries) {
            val ids = properties.clientIds(provider)
            val kakao = oauthSetting(environment, "kakao-app-id", properties.kakaoAppId, "OAUTH_KAKAO_APP_ID")
            when {
                ids.isEmpty() && provider == OAuthProvider.NAVER -> {
                    registry.configure(
                        provider.loginModule,
                        ConfigurationState.DISABLED,
                        ConfigurationReason.INTENTIONALLY_DISABLED,
                    )
                }

                ids.isEmpty() || (provider == OAuthProvider.KAKAO && kakao.isBlank()) -> {
                    registry.configure(
                        provider.loginModule,
                        ConfigurationState.MISSING,
                        ConfigurationReason.MISSING_SETTING,
                    )
                }

                ids.any { id -> id.any { it.isISOControl() || it.isWhitespace() } } ||
                    (
                        provider == OAuthProvider.KAKAO && kakao.trim().toLongOrNull()?.let {
                            it > 0
                        } != true
                    ) -> {
                    registry.configure(provider.loginModule, ConfigurationState.INVALID, ConfigurationReason.INVALID_SETTING)
                }

                else -> {
                    registry.configure(provider.loginModule, ConfigurationState.VALID, ConfigurationReason.VALIDATED)
                }
            }
        }
        val google = GoogleRevocationCredentials.resolve(environment, properties)
        val googleState = google.configuration(properties.clientIds(OAuthProvider.GOOGLE))
        registry.configure(
            ModuleId.GOOGLE_REVOCATION,
            googleState,
            when (googleState) {
                ConfigurationState.MISSING -> ConfigurationReason.MISSING_SETTING
                ConfigurationState.INVALID -> ConfigurationReason.INVALID_SETTING
                else -> ConfigurationReason.VALIDATED
            },
        )
        registry.configure(ModuleId.NAVER_REVOCATION, ConfigurationState.DISABLED, ConfigurationReason.UNSUPPORTED)
        val kakaoLogin = registry.snapshot().modules.first { it.module == ModuleId.KAKAO_LOGIN }
        registry.configure(ModuleId.KAKAO_REVOCATION, kakaoLogin.configuration, kakaoLogin.configurationReason)
        val apple = AppleRevocationCredentials.resolve(environment, properties)
        val ids = properties.clientIds(OAuthProvider.APPLE)
        when {
            !apple.hasRequiredSettings() || ids.isEmpty() -> {
                registry.configure(
                    ModuleId.APPLE_REVOCATION,
                    ConfigurationState.MISSING,
                    ConfigurationReason.MISSING_SETTING,
                )
            }

            apple.clientId.trim() !in ids || apple.secretAt(
                clock.instant(),
            ) == null -> {
                registry.configure(ModuleId.APPLE_REVOCATION, ConfigurationState.INVALID, ConfigurationReason.INVALID_SETTING)
            }

            else -> {
                registry.configure(ModuleId.APPLE_REVOCATION, ConfigurationState.VALID, ConfigurationReason.VALIDATED)
            }
        }
    }
}
