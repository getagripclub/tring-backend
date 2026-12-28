package club.getagrip.tring.holiday

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.RequestMatcher
import org.springframework.test.web.client.match.MockRestRequestMatchers.anything
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestClient
import tools.jackson.databind.json.JsonMapper
import java.nio.charset.StandardCharsets
import java.time.Duration

class KasiHolidayClientTest {
    @Test
    fun `already encoded service key is not encoded again`() {
        assertQuery("abc%2Bdef%3D", "serviceKey=abc%2Bdef%3D&solYear=2026&numOfRows=100&pageNo=1&_type=json")
    }

    @Test
    fun `each catalog is requested on its own path`() {
        val expectedQuery = "serviceKey=test-key&solYear=2026&numOfRows=100&pageNo=1&_type=json"
        for (operation in KasiOperation.entries) {
            val builder = RestClient.builder()
            val server = MockRestServiceServer.bindTo(builder).build()
            server
                .expect(
                    RequestMatcher { request ->
                        assertThat(request.uri.path).endsWith("/${operation.path}")
                        assertThat(request.uri.rawQuery).isEqualTo(expectedQuery)
                    },
                ).andRespond(withSuccess("{}", MediaType.APPLICATION_JSON))

            val body = client(builder, properties()).fetch(operation, 2026, null, 1)

            assertThat(body).isEqualTo("{}")
            server.verify()
        }
    }

    @Test
    fun `decoded service key is encoded once`() {
        assertQuery("abc+def=", "serviceKey=abc%2Bdef%3D&solYear=2026&numOfRows=100&pageNo=1&_type=json")
    }

    private fun assertQuery(
        serviceKey: String,
        expectedQuery: String,
    ) {
        val builder = RestClient.builder()
        val server = MockRestServiceServer.bindTo(builder).build()
        server
            .expect(
                RequestMatcher { request ->
                    assertThat(request.uri.path).endsWith("/getRestDeInfo")
                    assertThat(request.uri.rawQuery).isEqualTo(expectedQuery)
                    assertThat(request.uri.rawQuery).doesNotContain("%252")
                },
            ).andRespond(withSuccess("{}", MediaType.APPLICATION_JSON))

        val properties =
            HolidayProperties().apply {
                this.serviceKey = serviceKey
                baseUrl = "https://apis.data.go.kr/B090041/openapi/service/SpcdeInfoService"
            }
        val body = client(builder, properties).fetchRestDeInfo(2026, null, 1)

        assertThat(body).isEqualTo("{}")
        server.verify()
    }

    @Test
    fun `timeouts and server errors are retried up to three times`() {
        val builder = RestClient.builder()
        val server = MockRestServiceServer.bindTo(builder).build()
        val pauses = mutableListOf<Duration>()
        val retry = KasiRequestRetry(RetryPause { pauses += it }).apply { jitterMillis = { 0 } }
        repeat(2) {
            server
                .expect(anything())
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE).body("unavailable"))
        }
        server.expect(anything()).andRespond(withSuccess("{}", MediaType.APPLICATION_JSON))

        val body = client(builder, properties(), retry).fetchRestDeInfo(2026, null, 1)

        assertThat(body).isEqualTo("{}")
        assertThat(pauses).containsExactly(Duration.ofMillis(200), Duration.ofMillis(400))
        server.verify()
    }

    @Test
    fun `upstream HTTP errors do not expose the raw response body`() {
        val builder = RestClient.builder()
        val server = MockRestServiceServer.bindTo(builder).build()
        val marker = "synthetic-private-service-key"
        server.expect(anything()).andRespond(withStatus(HttpStatus.BAD_REQUEST).body(marker))
        assertThatThrownBy { client(builder, properties()).fetchRestDeInfo(2026, null, 1) }
            .isInstanceOf(KasiApiException::class.java)
            .hasMessageContaining("HTTP 400")
            .hasMessageNotContaining(marker)
        server.verify()
    }

    @Test
    fun `unregistered service key json is not retried`() {
        val builder = RestClient.builder()
        val server = MockRestServiceServer.bindTo(builder).build()
        server.expect(anything()).andRespond(
            withStatus(HttpStatus.FORBIDDEN)
                .contentType(MediaType("application", "json", StandardCharsets.UTF_8))
                .body(fixture("service-key-error.json")),
        )

        assertThatThrownBy { client(builder, properties()).fetchRestDeInfo(2026, null, 1) }
            .isInstanceOf(KasiApiException::class.java)
            .hasMessageContaining("30")
            .hasMessageContaining("등록되지 않은 서비스키")
        server.verify()
    }

    private fun client(
        builder: RestClient.Builder,
        properties: HolidayProperties,
        retry: KasiRequestRetry = KasiRequestRetry(RetryPause {}).apply { jitterMillis = { 0 } },
    ): KasiHolidayClient =
        KasiHolidayClient(
            restClient = builder.build(),
            properties = properties,
            parser = KasiHolidayParser(JsonMapper.builder().build()),
            retry = retry,
        )

    private fun properties() =
        HolidayProperties().apply {
            serviceKey = "test-key"
            baseUrl = "https://apis.data.go.kr/B090041/openapi/service/SpcdeInfoService"
        }

    private fun fixture(name: String): String =
        checkNotNull(javaClass.getResourceAsStream("/fixtures/kasi/$name")).bufferedReader().readText()
}
