package club.getagrip.dday.holiday

import club.getagrip.dday.holiday.client.KasiApiException
import club.getagrip.dday.holiday.client.KasiRequestRetry
import club.getagrip.dday.holiday.client.RetryPause
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.Duration

class KasiRequestRetryTest {
    @Test
    fun `a non retryable error stops on the first attempt`() {
        var calls = 0
        val retry = KasiRequestRetry(RetryPause { error("should not pause") })

        assertThatThrownBy {
            retry.run {
                calls += 1
                throw KasiApiException("KASI API error 30: 등록되지 않은 서비스키")
            }
        }.isInstanceOf(KasiApiException::class.java)
            .hasMessageContaining("30")
        assertThat(calls).isEqualTo(1)
    }

    @Test
    fun `retryable errors stop after three attempts`() {
        var calls = 0
        val pauses = mutableListOf<Duration>()
        val retry = KasiRequestRetry(RetryPause { pauses += it }).apply { jitterMillis = { 0 } }

        assertThatThrownBy {
            retry.run {
                calls += 1
                throw KasiApiException("KASI holiday API request failed", retryable = true)
            }
        }.isInstanceOf(KasiApiException::class.java)
            .hasMessageContaining("request failed")
        assertThat(calls).isEqualTo(3)
        assertThat(pauses).containsExactly(Duration.ofMillis(200), Duration.ofMillis(400))
    }
}
