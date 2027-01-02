package club.getagrip.tring.auth

import club.getagrip.tring.status.ModuleStatusRegistry
import club.getagrip.tring.time.StorageClock
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.Environment
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.web.client.RestClient
import java.net.http.HttpClient
import java.time.Duration

@Configuration
class OAuthConfig {
    @Bean
    @ConditionalOnProperty(
        prefix = "tring.auth.oauth",
        name = ["verifier"],
        havingValue = "remote",
        matchIfMissing = true,
    )
    fun oauthIdentityVerifier(
        clock: StorageClock,
        properties: OAuthProperties,
        environment: Environment,
    ): OAuthIdentityVerifier {
        val http = oauthRestClient()
        val utc = clock.asClock()
        return RemoteOAuthIdentityVerifier(
            idTokens = IdTokenVerifier(HttpJwksKeySource(http, utc), utc),
            profiles =
                OAuthProfileClient(
                    http,
                    oauthSetting(environment, "kakao-app-id", properties.kakaoAppId, "OAUTH_KAKAO_APP_ID"),
                ),
        )
    }

    @Bean
    fun appleAccountRevocation(
        clock: StorageClock,
        properties: OAuthProperties,
        environment: Environment,
        moduleStatus: ModuleStatusRegistry,
    ): AppleAccountRevocation {
        val http = oauthRestClient()
        val utc = clock.asClock()
        return AppleAccountRevocation(
            http,
            properties,
            IdTokenVerifier(HttpJwksKeySource(http, utc), utc),
            AppleRevocationCredentials.resolve(environment, properties),
            utc,
            moduleStatus,
        )
    }

    @Bean
    fun googleAccountRevocation(
        clock: StorageClock,
        properties: OAuthProperties,
        environment: Environment,
        moduleStatus: ModuleStatusRegistry,
    ): GoogleAccountRevocation {
        val http = oauthRestClient()
        val utc = clock.asClock()
        return GoogleAccountRevocation(
            http,
            properties,
            IdTokenVerifier(HttpJwksKeySource(http, utc), utc),
            GoogleRevocationCredentials.resolve(environment, properties),
            moduleStatus,
        )
    }

    @Bean
    fun providerAccountRevocation(
        apple: AppleAccountRevocation,
        kakao: KakaoAccountRevocation,
        google: GoogleAccountRevocation,
    ): ProviderAccountRevocation = ProviderAccountRevocation(apple, kakao, google)

    @Bean
    fun kakaoAccountRevocation(moduleStatus: ModuleStatusRegistry): KakaoAccountRevocation =
        KakaoAccountRevocation(oauthRestClient(), moduleStatus)

    private fun oauthRestClient(): RestClient {
        val httpClient =
            HttpClient
                .newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build()
        val requestFactory = JdkClientHttpRequestFactory(httpClient)
        requestFactory.setReadTimeout(READ_TIMEOUT)
        return RestClient.builder().requestFactory(requestFactory).build()
    }

    private companion object {
        val CONNECT_TIMEOUT: Duration = Duration.ofSeconds(3)
        val READ_TIMEOUT: Duration = Duration.ofSeconds(5)
    }
}
