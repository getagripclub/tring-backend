package club.getagrip.dday

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.boot.builder.SpringApplicationBuilder

class FlywayStartupTest {
    @Test
    fun `a failed migration aborts startup`() {
        val failure =
            runCatching {
                SpringApplicationBuilder(DdayApplication::class.java)
                    .properties(
                        "spring.datasource.url=jdbc:h2:mem:broken-flyway;DB_CLOSE_DELAY=-1",
                        "spring.datasource.username=sa",
                        "spring.datasource.password=",
                        "spring.flyway.locations=classpath:db/migration,classpath:db/broken",
                        "dday.auth.jwt-secret=test-jwt-secret-key-at-least-32-bytes",
                        "dday.auth.oauth.verifier=stub",
                        "dday.holidays.scheduling-enabled=false",
                    ).run()
                    .close()
            }.exceptionOrNull()
        assertThat(failure).isNotNull()
        val messages = generateSequence(failure) { it.cause }.mapNotNull { it.message }.toList()
        assertThat(messages.joinToString("\n")).contains("V7")
    }
}
