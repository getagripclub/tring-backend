package club.getagrip.dday.holiday

import java.net.http.HttpClient
import java.time.Clock
import java.time.Duration
import java.time.ZoneId
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.web.client.RestClient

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
    fun holidayClock(): Clock = Clock.system(ZoneId.of("Asia/Seoul"))

    @Bean
    fun kasiRestClient(): RestClient {
        val httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build()
        val requestFactory = JdkClientHttpRequestFactory(httpClient)
        requestFactory.setReadTimeout(Duration.ofSeconds(20))
        return RestClient.builder().requestFactory(requestFactory).build()
    }
}
