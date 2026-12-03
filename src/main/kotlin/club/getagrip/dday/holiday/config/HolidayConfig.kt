package club.getagrip.dday.holiday.config

import club.getagrip.dday.common.config.TimeProperties
import club.getagrip.dday.holiday.client.RetryPause
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.web.client.RestClient
import java.net.http.HttpClient
import java.time.Clock
import java.time.Duration

@Configuration
@EnableScheduling
@ConditionalOnProperty(
    prefix = "dday.holidays",
    name = ["scheduling-enabled"],
    havingValue = "true",
    matchIfMissing = true,
)
class HolidayScheduling

@Configuration
class HolidayConfig {
    @Bean
    fun holidayClock(time: TimeProperties): Clock = Clock.system(time.displayZone)

    @Bean
    fun kasiRestClient(): RestClient {
        val httpClient =
            HttpClient
                .newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .build()
        val requestFactory = JdkClientHttpRequestFactory(httpClient)
        requestFactory.setReadTimeout(READ_TIMEOUT)
        return RestClient.builder().requestFactory(requestFactory).build()
    }

    @Bean
    fun kasiRetryPause(): RetryPause =
        RetryPause { delay ->
            if (!delay.isZero && !delay.isNegative) {
                Thread.sleep(delay.toMillis())
            }
        }

    private companion object {
        val CONNECT_TIMEOUT: Duration = Duration.ofSeconds(3)
        val READ_TIMEOUT: Duration = Duration.ofSeconds(5)
    }
}
