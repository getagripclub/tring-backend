package club.getagrip.dday.auth.config

import club.getagrip.dday.auth.domain.OAuthIdentityVerifier
import club.getagrip.dday.auth.service.HttpJwksKeySource
import club.getagrip.dday.auth.service.IdTokenVerifier
import club.getagrip.dday.auth.service.OAuthProfileClient
import club.getagrip.dday.auth.service.RemoteOAuthIdentityVerifier
import club.getagrip.dday.common.time.StorageClock
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.web.client.RestClient
import java.net.http.HttpClient
import java.time.Duration

@Configuration
class OAuthConfig {
    @Bean
    @ConditionalOnProperty(
        prefix = "dday.auth.oauth",
        name = ["verifier"],
        havingValue = "remote",
        matchIfMissing = true,
    )
    fun oauthIdentityVerifier(clock: StorageClock): OAuthIdentityVerifier {
        val http = oauthRestClient()
        val utc = clock.asClock()
        return RemoteOAuthIdentityVerifier(
            idTokens = IdTokenVerifier(HttpJwksKeySource(http, utc), utc),
            profiles = OAuthProfileClient(http),
        )
    }

    private fun oauthRestClient(): RestClient {
        val httpClient =
            HttpClient
                .newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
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
