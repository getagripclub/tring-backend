package club.getagrip.dday.holiday.client

import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Duration
import java.util.concurrent.ThreadLocalRandom

fun interface RetryPause {
    fun await(delay: Duration)
}

@Component
class KasiRequestRetry(
    private val pause: RetryPause,
) {
    var jitterMillis: () -> Long = { ThreadLocalRandom.current().nextLong(0, JITTER_BOUND_MILLIS) }

    fun <T> run(block: () -> T): T {
        var last: KasiApiException? = null
        for (attempt in 1..MAX_ATTEMPTS) {
            try {
                return block()
            } catch (ex: KasiApiException) {
                if (!ex.retryable || attempt == MAX_ATTEMPTS) {
                    throw ex
                }
                last = ex
                val delay = backoff(attempt)
                log.warn(
                    "KASI holiday request failed on attempt {} of {}: {}",
                    attempt,
                    MAX_ATTEMPTS,
                    ex.message,
                )
                pause.await(delay)
            }
        }
        throw last ?: KasiApiException("KASI holiday API request failed")
    }

    private fun backoff(failedAttempt: Int): Duration {
        val base = BASE_BACKOFF_MILLIS * (1L shl (failedAttempt - 1))
        val jitter = jitterMillis().coerceIn(0, JITTER_BOUND_MILLIS - 1)
        return Duration.ofMillis(base + jitter)
    }

    private companion object {
        const val MAX_ATTEMPTS = 3
        const val BASE_BACKOFF_MILLIS = 200L
        const val JITTER_BOUND_MILLIS = 100L
        val log = LoggerFactory.getLogger(KasiRequestRetry::class.java)
    }
}
