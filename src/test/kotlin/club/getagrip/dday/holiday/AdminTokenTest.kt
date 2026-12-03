package club.getagrip.dday.holiday

import club.getagrip.dday.holiday.config.AdminTokens
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class AdminTokenTest {
    @Test
    fun `comparison matches only the configured token`() {
        assertThat(AdminTokens.matches("secret", "secret")).isTrue()
        assertThat(AdminTokens.matches("secret", "secret ")).isFalse()
        assertThat(AdminTokens.matches("secret", "other")).isFalse()
        assertThat(AdminTokens.matches("secret", null)).isFalse()
        assertThat(AdminTokens.matches("secret", "")).isFalse()
    }

    @Test
    fun `bearer header is parsed case insensitively`() {
        assertThat(AdminTokens.bearerToken("Bearer secret")).isEqualTo("secret")
        assertThat(AdminTokens.bearerToken("bearer secret")).isEqualTo("secret")
        assertThat(AdminTokens.bearerToken("Token secret")).isNull()
        assertThat(AdminTokens.bearerToken(null)).isNull()
        assertThat(AdminTokens.bearerToken("Bearer")).isNull()
    }
}
