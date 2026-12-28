package club.getagrip.tring.auth

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.jdbc.core.simple.JdbcClient
import java.util.UUID
import java.util.concurrent.TimeUnit

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["TRING_DISCORD_ERROR_WEBHOOK_URL="],
)
class DeviceAlertHistoryEndpointTest(
    @Autowired private val jdbc: JdbcClient,
) {
    @field:LocalServerPort
    var port: Int = 0

    @Test
    fun `tenth device creates sanitized administrator history even without configured Discord`() {
        val http = AuthHttp(port)
        val subject = UUID.randomUUID().toString()
        val first = UUID.randomUUID()

        fun login(id: UUID): Int =
            http
                .post(
                    "/auth/oauth/google",
                    oauthLoginJson(subject).dropLast(1) + """, "device":{"installationId":"$id","platform":"WEB"}}""",
                ).status

        fun statuses(): List<String?> =
            jdbc
                .sql("SELECT delivery_status FROM admin_alert WHERE kind = 'DEVICE_REGISTRATION_THRESHOLD'")
                .query(String::class.java)
                .list()

        assertThat(login(first)).isEqualTo(200)
        repeat(8) { assertThat(login(UUID.randomUUID())).isEqualTo(200) }
        assertThat(login(first)).isEqualTo(200)
        assertThat(statuses()).isEmpty()
        assertThat(login(UUID.randomUUID())).isEqualTo(200)

        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline && statuses() != listOf("DISABLED")) {
            Thread.sleep(20)
        }
        assertThat(statuses()).containsExactly("DISABLED")
        assertThat(login(first)).isEqualTo(200)
        assertThat(statuses()).containsExactly("DISABLED")
    }
}
