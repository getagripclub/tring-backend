package club.getagrip.tring

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.core.env.Environment

@SpringBootTest
class TringApplicationTests(
    @Autowired private val environment: Environment,
) {
    @Test
    fun contextLoads() {
        assertThat(environment.getProperty("tring.auth.oauth.verifier")).isEqualTo("stub")
    }
}
