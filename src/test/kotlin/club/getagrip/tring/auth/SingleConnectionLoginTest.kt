package club.getagrip.tring.auth

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import java.util.UUID
import javax.sql.DataSource

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "spring.datasource.hikari.maximum-pool-size=2",
        "spring.datasource.hikari.minimum-idle=0",
        "spring.datasource.hikari.connection-timeout=1000",
    ],
)
class SingleConnectionLoginTest(
    @Autowired private val dataSource: DataSource,
) {
    @field:LocalServerPort
    var port: Int = 0

    @Test
    fun `one available database connection can create a new session`() {
        dataSource.connection.use {
            val response = AuthHttp(port).post("/auth/oauth/google", oauthLoginJson("review-${UUID.randomUUID()}"))
            assertThat(response.status).isEqualTo(200)
        }
    }
}
