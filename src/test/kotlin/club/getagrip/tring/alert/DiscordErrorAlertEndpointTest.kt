package club.getagrip.tring.alert

import jakarta.servlet.Filter
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.Mockito.verify
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.annotation.Bean
import org.springframework.core.Ordered
import org.springframework.test.context.bean.override.mockito.MockitoBean
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DiscordErrorAlertEndpointTest {
    @field:LocalServerPort
    var port: Int = 0

    @MockitoBean
    lateinit var alerts: DiscordErrorAlerts

    @Test
    fun `uncaught servlet exceptions notify on real container error dispatch`() {
        val request = HttpRequest.newBuilder(URI.create("http://localhost:$port/ping")).build()
        val response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.discarding())
        assertEquals(500, response.statusCode())
        verify(alerts).notify(ErrorAlertKind.HTTP_5XX)
    }

    @TestConfiguration(proxyBeanMethods = false)
    class ThrowingFilterConfiguration {
        @Bean
        fun unhandledExceptionOnPing(): FilterRegistrationBean<Filter> =
            FilterRegistrationBean(Filter { _, _, _ -> error("synthetic crash") }).apply {
                order = Ordered.HIGHEST_PRECEDENCE + 1
                addUrlPatterns("/ping")
            }
    }
}
