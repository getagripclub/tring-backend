package club.getagrip.dday.holiday

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.RequestMatcher
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestClient

class KasiHolidayClientTest {
    @Test
    fun `already encoded service key is not encoded again`() {
        assertQuery("abc%2Bdef%3D", "serviceKey=abc%2Bdef%3D&solYear=2026&numOfRows=100&pageNo=1&_type=json")
    }

    @Test
    fun `decoded service key is encoded once`() {
        assertQuery("abc+def=", "serviceKey=abc%2Bdef%3D&solYear=2026&numOfRows=100&pageNo=1&_type=json")
    }

    private fun assertQuery(serviceKey: String, expectedQuery: String) {
        val builder = RestClient.builder()
        val server = MockRestServiceServer.bindTo(builder).build()
        server.expect(RequestMatcher { request ->
            assertThat(request.uri.path).endsWith("/getRestDeInfo")
            assertThat(request.uri.rawQuery).isEqualTo(expectedQuery)
            assertThat(request.uri.rawQuery).doesNotContain("%252")
        }).andRespond(withSuccess("{}", MediaType.APPLICATION_JSON))

        val properties = HolidayProperties().apply {
            this.serviceKey = serviceKey
            baseUrl = "https://apis.data.go.kr/B090041/openapi/service/SpcdeInfoService"
        }
        val body = KasiHolidayClient(builder.build(), properties).fetchRestDeInfo(2026, null, 1)

        assertThat(body).isEqualTo("{}")
        server.verify()
    }
}
