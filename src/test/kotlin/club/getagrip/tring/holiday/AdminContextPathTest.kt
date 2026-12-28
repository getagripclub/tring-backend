package club.getagrip.tring.holiday

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.web.client.RestClient

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "server.servlet.context-path=/test-prefix",
        "tring.admin.token=test-admin-token",
        "tring.holidays.service-key=",
    ],
)
class AdminContextPathTest {
    @field:LocalServerPort
    var port: Int = 0

    @Test
    fun `admin token is required under a servlet context path`() {
        val http = RestClient.builder().baseUrl("http://localhost:$port").build()

        fun status(token: String?): Int =
            http
                .post()
                .uri("/test-prefix/admin/holidays/sync")
                .headers { if (token != null) it.set("Authorization", "Bearer $token") }
                .exchange { _, response -> response.statusCode.value() }
        assertThat(status(null)).isEqualTo(401)
        assertThat(status("incorrect")).isEqualTo(401)
        assertThat(status("test-admin-token")).isEqualTo(503)
    }
}
